package sshpool

import (
	"context"
	"net/netip"
	"time"

	"github.com/emmaneyboy/and_mult/native/core/internal/dnstt"
	"golang.org/x/crypto/ssh"
)

type cloneEndReason int

// The last field in the Android clone-status array uses these values.
const (
	cloneRunning cloneEndReason = iota
	cloneDisconnected
	cloneKeepAliveFailed
)

type keepAliveConfig struct {
	Enabled         bool   `json:"enabled"`
	IntervalSeconds int    `json:"intervalSeconds"`
	TimeoutSeconds  int    `json:"timeoutSeconds"`
	Target          string `json:"target"`
}

type keepAliveOptions struct {
	interval time.Duration // zero disables probes
	timeout  time.Duration
	target   string
}

const (
	defaultKeepAliveInterval = 120 * time.Second
	defaultKeepAliveTimeout  = 20 * time.Second
	minKeepAliveInterval     = 5
	maxKeepAliveInterval     = 900
	minKeepAliveTimeout      = 1
	maxKeepAliveTimeout      = 60
)

func resolveKeepAlive(config *keepAliveConfig) (keepAliveOptions, bool) {
	if config == nil {
		return keepAliveOptions{interval: defaultKeepAliveInterval, timeout: defaultKeepAliveTimeout}, true
	}
	if !config.Enabled {
		return keepAliveOptions{}, true
	}
	if config.IntervalSeconds < minKeepAliveInterval || config.IntervalSeconds > maxKeepAliveInterval ||
		config.TimeoutSeconds < minKeepAliveTimeout || config.TimeoutSeconds > maxKeepAliveTimeout {
		return keepAliveOptions{}, false
	}
	if config.Target != "" {
		target, err := netip.ParseAddrPort(config.Target)
		if err != nil || target.Port() == 0 || target.Addr().IsUnspecified() || target.Addr().IsMulticast() || target.Addr().Zone() != "" {
			return keepAliveOptions{}, false
		}
	}
	return keepAliveOptions{interval: time.Duration(config.IntervalSeconds) * time.Second,
		timeout: time.Duration(config.TimeoutSeconds) * time.Second, target: config.Target}, true
}

func (p *Pool) SetKeepAlivePaused(paused bool) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.keepAlivePaused == paused {
		return
	}
	p.keepAlivePaused = paused
	if p.keepAliveChanged != nil {
		close(p.keepAliveChanged)
	}
	p.keepAliveChanged = make(chan struct{})
}

func (p *Pool) waitForKeepAlive(ctx context.Context) bool {
	for {
		p.mu.Lock()
		if !p.keepAlivePaused {
			p.mu.Unlock()
			return ctx.Err() == nil
		}
		changed := p.keepAliveChanged
		p.mu.Unlock()
		select {
		case <-ctx.Done():
			return false
		case <-changed:
		}
	}
}

func (p *Pool) canProbe(clone *sshClone) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	return !p.keepAlivePaused && !clone.draining && clone.ctx.Err() == nil
}

func (p *Pool) watchClone(clone *sshClone, session *dnstt.Session, client *ssh.Client, keepAlive keepAliveOptions) {
	defer session.Close()
	stopAbort := context.AfterFunc(clone.ctx, session.Abort)
	defer stopAbort()
	end := cloneDisconnected
	defer func() {
		p.mu.Lock()
		clone.endReason = end
		clone.cancel()
		p.mu.Unlock()
	}()
	closed := make(chan struct{})
	go func() {
		client.Wait()
		close(closed)
	}()
	var tick <-chan time.Time
	var timer *time.Timer
	if keepAlive.interval != 0 {
		timer = time.NewTimer(keepAlive.interval)
		defer timer.Stop()
		tick = timer.C
	}
	for {
		select {
		case <-closed:
			return
		case <-clone.ctx.Done():
			return
		case <-tick:
			if !p.canProbe(clone) {
				if !p.waitForKeepAlive(clone.ctx) {
					return
				}
				timer.Reset(keepAlive.interval)
				continue
			}
			started := time.Now()
			if !probeKeepAlive(clone.ctx, client, keepAlive, session.Abort) {
				end = cloneKeepAliveFailed
				return
			}
			sampleMs := float64(max(1, time.Since(started).Milliseconds()))
			p.mu.Lock()
			clone.lastKeepAliveMillis = time.Now().UnixMilli()
			clone.recordResponseTime(sampleMs)
			p.mu.Unlock()
			timer.Reset(keepAlive.interval)
		}
	}
}

func probeKeepAlive(ctx context.Context, client *ssh.Client, keepAlive keepAliveOptions, abort func()) bool {
	check, cancel := context.WithTimeout(ctx, keepAlive.timeout)
	defer cancel()
	stopAbort := context.AfterFunc(check, abort)
	var err error
	if keepAlive.target == "" {
		// Even a negative SSH reply shows that the session is responsive.
		_, _, err = client.SendRequest("keepalive@openssh.com", true, nil)
	} else {
		// Opening an SSH forwarding channel tests the real egress path without sending application data.
		conn, dialErr := client.DialContext(check, "tcp", keepAlive.target)
		err = dialErr
		if err == nil {
			conn.Close()
		}
	}
	return stopAbort() && err == nil && check.Err() == nil
}
