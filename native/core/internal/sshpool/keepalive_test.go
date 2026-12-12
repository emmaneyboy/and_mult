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

func TestKeepAliveDefaultsToBatteryFriendlyInterval(t *testing.T) {
	options, valid := resolveKeepAlive(nil)
	if !valid || options.interval != 120*time.Second {
		t.Fatalf("default keep-alive interval = %v, valid = %t; want 2m, true", options.interval, valid)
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

func TestKeepAliveSkipsPausedAndDrainingClones(t *testing.T) {
	var pool Pool
	id := pool.Add(1)
	clone := pool.clones[id]
	clone.client = &ssh.Client{}
	defer pool.Close()
	if !pool.canProbe(clone) {
		t.Fatal("a connected clone should run keep alive")
	}
	pool.SetKeepAlivePaused(true)
	if pool.canProbe(clone) {
		t.Fatal("keep alive ran while Android suspended probes")
	}
	pool.SetDraining(id, true)
	pool.SetKeepAlivePaused(false)
	if pool.canProbe(clone) {
		t.Fatal("keep alive ran on a draining clone")
	}
	pool.SetDraining(id, false)
	if !pool.canProbe(clone) {
		t.Fatal("keep alive did not resume after canceling drain")
	}
	pool.Remove(id)
	if pool.canProbe(clone) {
		t.Fatal("keep alive ran on a stopped clone")
	}
}

func TestPausedKeepAliveWaitsForResume(t *testing.T) {
	var pool Pool
	pool.SetKeepAlivePaused(true)
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Millisecond)
	defer cancel()
	if pool.waitForKeepAlive(ctx) {
		t.Fatal("keep alive did not wait while paused")
	}

	pool.SetKeepAlivePaused(false)
	if !pool.waitForKeepAlive(context.Background()) {
		t.Fatal("keep alive did not resume")
	}
}
