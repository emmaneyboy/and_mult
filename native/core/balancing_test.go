package main

import (
	"testing"

	"golang.org/x/crypto/ssh"
)

func TestWeightedRoundRobinKeepsRatio(t *testing.T) {
	var pool clonePool
	first, second := pool.add(3), pool.add(1)
	pool.clones[first].client = &ssh.Client{}
	pool.clones[second].client = &ssh.Client{}
	pool.setMode(balanceWeightedRoundRobin)
	counts := make(map[int64]int)
	for round := 0; round < 20; round++ {
		// Reapplying unchanged settings must not reset round-robin progress.
		pool.setMode(balanceWeightedRoundRobin)
		pool.setWeight(first, 3)
		clone := pool.reserve(nil)
		if clone == nil {
			t.Fatal("no clone selected")
		}
		counts[clone.id]++
		clone.opening--
		pool.release(clone)
	}
	if counts[first] != 15 || counts[second] != 5 {
		t.Fatalf("unexpected weighted round-robin distribution: %v", counts)
	}
}

func TestSwitchBalancingUsesLiveClones(t *testing.T) {
	var pool clonePool
	fastID, wideID := pool.add(1), pool.add(4)
	fast, wide := pool.clones[fastID], pool.clones[wideID]
	fast.client, wide.client = &ssh.Client{}, &ssh.Client{}
	fast.latencyMs, wide.latencyMs = 20, 80
	fast.active, wide.active = 1, 3

	pool.setMode(balanceWeightedLeastConnections)
	if clone := pool.reserve(nil); clone != wide {
		t.Fatalf("weighted least connections chose %v instead of the lighter relative load", clone)
	}
	pool.setMode(balanceLowestLatency)
	if clone := pool.reserve(nil); clone != fast {
		t.Fatalf("lowest latency chose %v instead of the faster clone", clone)
	}
	if clone := pool.reserve(map[*sshClone]bool{fast: true}); clone != wide {
		t.Fatal("a clone already tried by this connection was selected again")
	}
	pool.remove(fast.id)
	if clone := pool.reserve(nil); clone != wide {
		t.Fatal("a stopped clone was selected")
	}
}
