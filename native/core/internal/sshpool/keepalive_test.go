package sshpool

import (
	"context"
	"errors"
	"net"
	"sync/atomic"
	"testing"
	"time"

	"github.com/emmaneyboy/and_mult/native/core/internal/testssh"
	"golang.org/x/crypto/ssh"
)

func TestKeepAliveUsesSelectedSSHForward(t *testing.T) {
	server := testssh.Start(t, false, nil)
	client, err := ssh.Dial("tcp", server.Address, &ssh.ClientConfig{
		Config: ssh.Config{Compression: true},
		User: testssh.User, Auth: []ssh.AuthMethod{ssh.Password(testssh.Password)}, Timeout: 5 * time.Second,
		HostKeyCallback: func(_ string, _ net.Addr, key ssh.PublicKey) error {
			if ssh.FingerprintSHA256(key) != server.Fingerprint {
				return errors.New("unexpected test host key")
			}
			return nil
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	defer client.Close()
	testssh.CheckAlgorithms(t, client.Conn.(ssh.AlgorithmsConnMetadata).Algorithms(), "", "none")
	if _, err := probeDNS(context.Background(), client, [2]string{"192.0.2.54:53", testssh.DNS2}); err != nil {
		t.Fatalf("VPN DNS probe did not fall back to DNS 2: %v", err)
	}
	var aborted atomic.Bool
	abort := func() {
		aborted.Store(true)
		client.Close()
	}
	options := keepAliveOptions{timeout: 3 * time.Second, target: testssh.DNS1}
	if !probeKeepAlive(context.Background(), client, options, abort) {
		t.Fatal("a reachable forwarding target did not pass the check")
	}
	options.target = "192.0.2.53:443" // The test SSH server rejects this channel.
	if probeKeepAlive(context.Background(), client, options, abort) {
		t.Fatal("a rejected TCP forward must fail the check even when SSH responds")
	}
	options.target = ""
	if !probeKeepAlive(context.Background(), client, options, abort) || aborted.Load() {
		t.Fatal("a responsive SSH session did not pass the SSH-only check")
	}
}

func TestUDPBufferDefaultsAndBounds(t *testing.T) {
	if got := udpBufferSize(0); got != 32768 {
		t.Fatalf("default UDP buffer = %d bytes, want 32768", got)
	}
	if got := udpBufferSize(65536); got != 65536 {
		t.Fatalf("custom UDP buffer = %d bytes, want 65536", got)
	}
	if udpBufferSize(1024) != 0 || udpBufferSize(1024*1024+1) != 0 {
		t.Fatal("an out-of-range buffer was accepted")
	}
}
