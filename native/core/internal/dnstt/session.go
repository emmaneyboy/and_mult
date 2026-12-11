package dnstt

import (
	"context"
	"errors"
	"net"
	"sync"
	"time"

	"github.com/emmaneyboy/and_mult/native/core/internal/wire"
	"github.com/flynn/noise"
	"github.com/xtaci/kcp-go/v5"
	"github.com/xtaci/smux"
	"www.bamsoftware.com/git/dnstt.git/dns"
	dnsttNoise "www.bamsoftware.com/git/dnstt.git/noise"
	"www.bamsoftware.com/git/dnstt.git/turbotunnel"
)

var ErrConfig = errors.New("invalid dnstt configuration")

const (
	muxKeepAliveTimeout = 2 * time.Minute
	muxStreamBuffer     = 1024 * 1024
	noisePayloadLimit   = 4096
)

type Session struct {
	packets   *dnsTransport
	kcp       *kcp.UDPSession
	mux       *smux.Session
	abortOnce sync.Once
}

func (s *Session) Abort() {
	s.abortOnce.Do(func() {
		s.packets.Close()
		s.kcp.Close()
	})
}

func (s *Session) Close() {
	s.Abort()
	s.mux.Close()
}

func (s *Session) OpenStream() (net.Conn, error) { return s.mux.OpenStream() }

// Establish upstream dnstt's KCP -> Noise NK -> smux v2 stack. Wrap Noise
// messages synchronously so closing KCP also interrupts the decrypted reader.
func Open(ctx context.Context, udp *net.UDPConn, host, publicKey string) (*Session, error) {
	domain, err := dns.ParseName(host)
	if err != nil || len(domain) == 0 {
		udp.Close()
		return nil, ErrConfig
	}
	capacity := 254
	for _, label := range domain {
		capacity -= len(label) + 1
	}
	mtu := capacity*63/64*5/8 - 8 - 1 - queryPadding - 1
	key, err := dnsttNoise.DecodeKey(publicKey)
	if err != nil || mtu < 80 {
		udp.Close()
		return nil, ErrConfig
	}
	packets := newDNSTransport(udp, domain)
	kcpConn, err := kcp.NewConn2(packets.peer, nil, 0, 0, packets)
	if err != nil {
		packets.Close()
		return nil, err
	}
	session := &Session{packets: packets, kcp: kcpConn}
	stopAbort := context.AfterFunc(ctx, session.Abort)
	defer stopAbort()
	kcpConn.SetStreamMode(true)
	kcpConn.SetNoDelay(0, 0, 0, 1)
	kcpConn.SetWindowSize(turbotunnel.QueueSize/2, turbotunnel.QueueSize/2)
	if !kcpConn.SetMtu(mtu) {
		session.Abort()
		return nil, ErrConfig
	}
	secured, err := openNoise(kcpConn, key)
	if err != nil {
		session.Abort()
		return nil, err
	}
	cfg := smux.DefaultConfig()
	cfg.Version = 2
	cfg.KeepAliveTimeout = muxKeepAliveTimeout
	cfg.MaxStreamBuffer = muxStreamBuffer
	session.mux, err = smux.Client(secured, cfg)
	if err != nil {
		session.Abort()
		return nil, err
	}
	if ctx.Err() != nil {
		session.Close()
		return nil, ctx.Err()
	}
	return session, nil
}

// Noise framing follows dnstt's CC0-1.0 noise package. smux uses one reader
// and one writer, each with a separate cipher state.
type noiseConn struct {
	net.Conn
	send, receive *noise.CipherState
	pending       []byte
}

func openNoise(conn net.Conn, key []byte) (*noiseConn, error) {
	hs, err := noise.NewHandshakeState(noise.Config{
		CipherSuite: noise.NewCipherSuite(noise.DH25519, noise.CipherChaChaPoly, noise.HashBLAKE2s),
		Pattern:     noise.HandshakeNK,
		Initiator:   true,
		Prologue:    []byte("dnstt 2020-04-13"),
		PeerStatic:  key,
	})
	if err != nil {
		return nil, err
	}
	request, _, _, err := hs.WriteMessage(nil, nil)
	if err != nil {
		return nil, err
	}
	if err := wire.WriteFrame16(conn, request); err != nil {
		return nil, err
	}
	response, err := wire.ReadFrame16(conn)
	if err != nil {
		return nil, err
	}
	payload, send, receive, err := hs.ReadMessage(nil, response)
	if err != nil {
		return nil, err
	}
	if len(payload) != 0 {
		return nil, errors.New("unexpected dnstt handshake payload")
	}
	return &noiseConn{Conn: conn, send: send, receive: receive}, nil
}

func (c *noiseConn) Read(buf []byte) (int, error) {
	if len(buf) == 0 {
		return 0, nil
	}
	for len(c.pending) == 0 {
		frame, err := wire.ReadFrame16(c.Conn)
		if err != nil {
			return 0, err
		}
		c.pending, err = c.receive.Decrypt(frame[:0], nil, frame)
		if err != nil {
			return 0, err
		}
	}
	n := copy(buf, c.pending)
	c.pending = c.pending[n:]
	return n, nil
}

func (c *noiseConn) Write(buf []byte) (int, error) {
	total := 0
	for len(buf) != 0 {
		n := min(len(buf), noisePayloadLimit)
		frame, err := c.send.Encrypt(nil, nil, buf[:n])
		if err != nil {
			return total, err
		}
		if err := wire.WriteFrame16(c.Conn, frame); err != nil {
			return total, err
		}
		total += n
		buf = buf[n:]
	}
	return total, nil
}

