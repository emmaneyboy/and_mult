package sshpool

import (
	"context"
	"crypto/subtle"
	"errors"
	"net"
	"slices"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/emmaneyboy/and_mult/native/core/internal/dnstt"
	"golang.org/x/crypto/ssh"
)

const (
	cloneHandshakeTimeout = 50 * time.Second
	channelOpenTimeout    = 15 * time.Second
	maxPendingOpens       = 16
	maxCloneFlows         = 192
	maxDialAttempts       = 3
	defaultUDPBuffer      = 32 * 1024
	minUDPBuffer          = 4 * 1024
	maxUDPBuffer          = 1024 * 1024
	previousSampleWeight  = 0.8
	latestSampleWeight    = 0.2
)

type Config struct {
	Host               string           `json:"host"`
	DNSTTKey           string           `json:"dnsttKey"`
	Username           string           `json:"username"`
	Password           []byte           `json:"-"`
	PrivateKey         []byte           `json:"-"`
	Passphrase         []byte           `json:"-"`
	Fingerprint        string           `json:"fingerprint"`
	SendBufferBytes    int              `json:"sendBufferBytes"`
	ReceiveBufferBytes int              `json:"receiveBufferBytes"`
	Cipher             string           `json:"cipher"`
	Compression        bool             `json:"compression"`
	MaxFlows           int              `json:"maxFlows"`
	KeepAlive          *keepAliveConfig `json:"keepAlive"`
}

type Pool struct {
	mu                        sync.Mutex
	nextID                    int64
	clones                    map[int64]*sshClone
	mode                      balanceMode
	sequence                  uint64
	desktopRoundRobinIndex    int
	desktopWeightedRoundRobin map[int64]desktopWeightedRoundRobinState
	keepAlivePaused           bool
	keepAliveChanged          chan struct{}
}

type sshClone struct {
	id                  int64
	ctx                 context.Context
	cancel              context.CancelFunc
	client              *ssh.Client // published once, after authentication
	weight              int
	maxFlows            int
	draining            bool
	active              int
	opening             int
	latencyMs           float64
	recentResponseMs    float64
	failureRate         float64
	credit              int
	lastPicked          uint64
	lastKeepAliveMillis int64
	endReason           cloneEndReason
}

func (p *Pool) Add(weight int) int64 {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.clones == nil {
		p.clones = make(map[int64]*sshClone)
	}
	p.nextID++
	ctx, cancel := context.WithCancel(context.Background())
	p.clones[p.nextID] = &sshClone{id: p.nextID, ctx: ctx, cancel: cancel,
		weight: min(100, max(1, weight)), maxFlows: maxCloneFlows}
	return p.nextID
}

func (p *Pool) Remove(id int64) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if c := p.clones[id]; c != nil {
		delete(p.clones, id)
		c.cancel()
		if c.client != nil && p.mode == balanceWeightedRoundRobin {
			p.resetRoundRobin()
		}
	}
}

func (p *Pool) Close() {
	p.mu.Lock()
	defer p.mu.Unlock()
	for _, clone := range p.clones {
		clone.cancel()
	}
	clear(p.clones)
}

func (p *Pool) SetDraining(id int64, draining bool) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	clone := p.clones[id]
	if clone == nil || clone.ctx.Err() != nil {
		return false
	}
	if clone.client == nil {
		// Atomically prevent an in-progress handshake from entering the pool as the
		// caller stops the clone. There are no relayed flows to wait for yet.
		if draining {
			clone.cancel()
		}
		return false
	}
	if clone.draining != draining {
		clone.draining = draining
		if p.mode == balanceWeightedRoundRobin {
			p.resetRoundRobin()
		}
	}
	return true
}

func (p *Pool) SetWeight(id int64, weight int) {
	p.mu.Lock()
	defer p.mu.Unlock()
	weight = min(100, max(1, weight))
	if c := p.clones[id]; c != nil && c.weight != weight {
		c.weight = weight
		if p.mode == balanceWeightedRoundRobin {
			p.resetRoundRobin()
		}
	}
}

type Statistics struct {
	LatencyMs           int64
	ActiveConnections   int64
	FailurePermille     int64
	LastKeepAliveMillis int64
	EndReason           cloneEndReason
	Drained             bool
}

func (p *Pool) Stats(id int64) *Statistics {
	p.mu.Lock()
	defer p.mu.Unlock()
	c := p.clones[id]
	if c == nil || c.client == nil {
		return nil
	}
	return &Statistics{
		LatencyMs: int64(c.latencyMs), ActiveConnections: int64(c.active),
		FailurePermille: int64(c.failureRate * 1000), LastKeepAliveMillis: c.lastKeepAliveMillis,
		EndReason: c.endReason, Drained: c.draining && c.active == 0 && c.opening == 0,
	}
}

// Connect takes ownership of the connected UDP socket and clears the credential buffers,
// including on failure. The caller must pass fresh buffers for each attempt.
// Results are fixed diagnostic codes; SSH server messages and secrets stay out of the UI and logs.
func (p *Pool) Connect(id int64, udp *net.UDPConn, config Config, dns [2]string) string {
	defer clear(config.Password)
	defer clear(config.PrivateKey)
	defer clear(config.Passphrase)
	p.mu.Lock()
	clone := p.clones[id]
	p.mu.Unlock()
	if clone == nil || clone.ctx.Err() != nil {
		udp.Close()
		return "stopped"
	}
	keepAlive, valid := resolveKeepAlive(config.KeepAlive)
	send := udpBufferSize(config.SendBufferBytes)
	receive := udpBufferSize(config.ReceiveBufferBytes)
	if !valid || send == 0 || receive == 0 || config.MaxFlows < 0 || config.MaxFlows > maxCloneFlows ||
		(config.Cipher != "" && !slices.Contains(ssh.SupportedAlgorithms().Ciphers, config.Cipher)) {
		udp.Close()
		return "settings"
	}
	auth, status := config.authMethod()
	if auth == nil {
		udp.Close()
		return status
	}
	if err := udp.SetWriteBuffer(send); err != nil {
		udp.Close()
		return "buffers"
	}
	if err := udp.SetReadBuffer(receive); err != nil {
		udp.Close()
		return "buffers"
	}
	ctx, cancel := context.WithTimeout(clone.ctx, cloneHandshakeTimeout)
	defer cancel()
	session, err := dnstt.Open(ctx, udp, config.Host, config.DNSTTKey)
	if err != nil && clone.ctx.Err() != nil {
		return "stopped"
	}
	if errors.Is(err, dnstt.ErrConfig) {
		return "config"
	}
	if err != nil {
		return "dnstt"
	}
	stopAbort := context.AfterFunc(ctx, session.Abort)
	defer stopAbort()
	client, err := openSSH(session, config, auth)
	clear(config.Password)
	if err != nil {
		session.Close()
		if clone.ctx.Err() != nil {
			return "stopped"
		}
		return sshStatus(err)
	}
	// Confirm that the SSH account can forward to at least one VPN DNS upstream before
	// admitting the clone to the pool or establishing the Android TUN.
	latency, err := probeDNS(ctx, client, dns)
	if err != nil {
		session.Close()
		if clone.ctx.Err() != nil {
			return "stopped"
		}
		var denied *ssh.OpenChannelError
		if errors.As(err, &denied) && denied.Reason == ssh.Prohibited {
			return "forward"
		}
		return "dns_unreachable"
	}
	p.mu.Lock()
	if p.clones[id] != clone || clone.ctx.Err() != nil {
		p.mu.Unlock()
		session.Close()
		return "stopped"
	}
	if ctx.Err() != nil || !stopAbort() {
		p.mu.Unlock()
		session.Close()
		return "dns_unreachable"
	}
	clone.client = client
	if config.MaxFlows != 0 {
		clone.maxFlows = config.MaxFlows
	}
	clone.latencyMs = float64(max(1, latency.Milliseconds()))
	clone.endReason = cloneRunning
	if p.mode == balanceWeightedRoundRobin {
		p.resetRoundRobin()
	}
	p.mu.Unlock()
	go p.watchClone(clone, session, client, keepAlive)
	return "ok"
}

func udpBufferSize(value int) int {
	if value == 0 {
		return defaultUDPBuffer
	}
	if value < minUDPBuffer || value > maxUDPBuffer {
		return 0
	}
	return value
}

type hostKeyError struct {
	fingerprint string
	changed     bool
}

func (e *hostKeyError) Error() string { return "SSH host key is not trusted" }

func openSSH(session *dnstt.Session, config Config, auth ssh.AuthMethod) (*ssh.Client, error) {
	stream, err := session.OpenStream()
	if err != nil {
		return nil, err
	}
	pinned := config.Fingerprint
	algorithms := ssh.SupportedAlgorithms()
	if config.Cipher != "" {
		algorithms.Ciphers = []string{config.Cipher}
	}
	sshConfig := &ssh.ClientConfig{
		Config: ssh.Config{
			KeyExchanges: algorithms.KeyExchanges,
			Ciphers:      algorithms.Ciphers,
			MACs:         algorithms.MACs,
			Compression:  config.Compression,
		},
		User:              config.Username,
		Auth:              []ssh.AuthMethod{auth},
		HostKeyAlgorithms: algorithms.HostKeys,
		HostKeyCallback: func(_ string, _ net.Addr, key ssh.PublicKey) error {
			fingerprint := ssh.FingerprintSHA256(key)
			if subtle.ConstantTimeCompare([]byte(pinned), []byte(fingerprint)) != 1 {
				return &hostKeyError{fingerprint: fingerprint, changed: pinned != ""}
			}
			return nil
		},
	}
	conn, channels, requests, err := ssh.NewClientConn(stream, config.Host, sshConfig)
	if err != nil {
		return nil, err
	}
	return ssh.NewClient(conn, channels, requests), nil
}

func sshStatus(err error) string {
	var untrusted *hostKeyError
	if errors.As(err, &untrusted) {
		if untrusted.changed {
			return "changed"
		}
		return "trust:" + untrusted.fingerprint
	}
	var unsupported *ssh.AlgorithmNegotiationError
	if errors.As(err, &unsupported) {
		return "algorithms"
	}
	// x/crypto wraps its authentication error once and has no exported type for it.
	if cause := errors.Unwrap(err); cause != nil && strings.HasPrefix(cause.Error(), "ssh: unable to authenticate, attempted methods ") {
		return "auth"
	}
	return "ssh"
}

func (p *Pool) reserve(excluded map[*sshClone]bool) *sshClone {
	p.mu.Lock()
	defer p.mu.Unlock()
	eligible := make([]*sshClone, 0, len(p.clones))
	for _, candidate := range p.clones {
		if candidate.client == nil || candidate.ctx.Err() != nil || candidate.draining || candidate.active >= candidate.maxFlows ||
			candidate.opening >= maxPendingOpens || excluded[candidate] {
			continue
		}
		eligible = append(eligible, candidate)
	}
	if len(eligible) == 0 {
		return nil
	}
	if p.mode >= balanceDesktopAdaptive {
		sort.Slice(eligible, func(i, j int) bool { return eligible[i].id < eligible[j].id })
	}
	selected := p.pick(eligible)
	p.sequence++
	selected.lastPicked = p.sequence
	selected.active++
	selected.opening++
	return selected
}

type Upstream struct {
	net.Conn
	ctx      context.Context
	release  func()
	closed   sync.Once
	closeErr error
}

func (u *Upstream) Context() context.Context { return u.ctx }

func (u *Upstream) Close() error {
	u.closed.Do(func() {
		defer u.release()
		u.closeErr = u.Conn.Close()
	})
	return u.closeErr
}

func (u *Upstream) CloseWrite() error {
	return u.Conn.(interface{ CloseWrite() error }).CloseWrite()
}

func (p *Pool) Dial(ctx context.Context, destination string) (*Upstream, error) {
	tried := make(map[*sshClone]bool, maxDialAttempts)
	lastErr := errors.New("no healthy SSH clone")
	for len(tried) < maxDialAttempts && ctx.Err() == nil {
		clone := p.reserve(tried)
		if clone == nil {
			break
		}
		tried[clone] = true
		started := time.Now()
		attempt, cancel := context.WithTimeout(ctx, channelOpenTimeout)
		conn, err := p.open(attempt, clone, destination)
		cancel()
		p.recordOutcome(clone, time.Since(started), err, ctx.Err() == nil)
		if err == nil {
			return &Upstream{Conn: conn, ctx: clone.ctx, release: func() { p.release(clone) }}, nil
		}
		p.release(clone)
		lastErr = err
	}
	return nil, lastErr
}

func (p *Pool) open(ctx context.Context, clone *sshClone, destination string) (net.Conn, error) {
	type result struct {
		conn net.Conn
		err  error
	}
	completed := make(chan result)
	// SSH has no per-channel cancellation packet before OPEN is answered. Keep
	// the pending slot charged until the server answers or this SSH session ends.
	go func() {
		defer func() {
			p.mu.Lock()
			clone.opening--
			p.mu.Unlock()
		}()
		conn, err := clone.client.Dial("tcp", destination)
		select {
		case completed <- result{conn, err}:
		case <-ctx.Done():
			if conn != nil {
				conn.Close()
			}
		case <-clone.ctx.Done():
			if conn != nil {
				conn.Close()
			}
		}
	}()
	select {
	case r := <-completed:
		return r.conn, r.err
	case <-clone.ctx.Done():
		return nil, clone.ctx.Err()
	case <-ctx.Done():
		return nil, ctx.Err()
	}
}

func (p *Pool) release(clone *sshClone) {
	p.mu.Lock()
	defer p.mu.Unlock()
	clone.active--
}

func (p *Pool) recordOutcome(clone *sshClone, elapsed time.Duration, err error, penalize bool) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if err == nil {
		sampleMs := float64(max(1, elapsed.Milliseconds()))
		clone.recordResponseTime(sampleMs)
		clone.latencyMs = previousSampleWeight*clone.latencyMs + latestSampleWeight*sampleMs
		clone.failureRate *= previousSampleWeight
		return
	}
	var destinationError *ssh.OpenChannelError
	if penalize && !errors.As(err, &destinationError) {
		clone.failureRate = previousSampleWeight*clone.failureRate + latestSampleWeight
	}
}
