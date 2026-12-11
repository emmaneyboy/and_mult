package sshpool

import (
	"context"
	"errors"
	"time"

	"golang.org/x/crypto/ssh"
)

func probeDNS(ctx context.Context, client *ssh.Client, servers [2]string) (time.Duration, error) {
	lastErr := errors.New("no VPN DNS server configured")
	for _, address := range servers {
		if address == "" {
			continue
		}
		started := time.Now()
		probeCtx, cancel := context.WithTimeout(ctx, channelOpenTimeout)
		conn, err := client.DialContext(probeCtx, "tcp", address)
		cancel()
		if err == nil {
			latency := time.Since(started)
			conn.Close()
			return latency, nil
		}
		lastErr = err
		if ctx.Err() != nil {
			break
		}
	}
	return 0, lastErr
}
