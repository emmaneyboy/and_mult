package main

import (
	"testing"
	"time"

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

func TestPowerOfTwoChoicesSamplesDistinctClones(t *testing.T) {
	var pool clonePool
	pool.setMode(balancePowerOfTwoChoices)
	best := &sshClone{id: 1, weight: 4, active: 1, latencyMs: 40}
	middle := &sshClone{id: 2, weight: 1, active: 2, latencyMs: 10, failureRate: 0.25}
	worst := &sshClone{id: 3, weight: 2, active: 4, latencyMs: 100}
	eligible := []*sshClone{best, middle, worst}
	if got := pool.pick(eligible[2:]); got != worst {
		t.Fatal("the only eligible clone was not selected")
	}
	for range 32 {
		if got := pool.pick(eligible[:2]); got != best {
			t.Fatal("the clone with the higher Adaptive score was not selected")
		}
	}
	sawMiddle := false
	for range 256 {
		switch pool.pick(eligible) {
		case worst:
			t.Fatal("the lowest-scoring clone won a sample of two distinct clones")
		case middle:
			sawMiddle = true
		}
	}
	if !sawMiddle {
		t.Fatal("the best clone was selected even when it should have been left out of some samples")
	}
}

func TestRandomBalancingDistributions(t *testing.T) {
	var pool clonePool
	heavy := &sshClone{weight: 4, active: 100, opening: 12, latencyMs: 300, failureRate: 0.75}
	light := &sshClone{weight: 1, latencyMs: 10}
	eligible := []*sshClone{heavy, light}
	const samples = 2_000
	// Wide bounds distinguish 4:1 odds and uniform odds without depending on the random sequence.
	for _, test := range []struct {
		mode     balanceMode
		min, max int
	}{
		{balanceWeightedRandom, 1_400, 1_800},
		{balanceRandom, 800, 1_200},
	} {
		pool.setMode(test.mode)
		picked := 0
		for range samples {
			if pool.pick(eligible) == heavy {
				picked++
			}
		}
		if picked < test.min || picked > test.max {
			t.Errorf("mode %d picked the higher-weight clone %d times out of %d, want %d–%d", test.mode, picked, samples, test.min, test.max)
		}
	}
}

func TestPriorityFailoverUsesHighestAvailableTier(t *testing.T) {
	var pool clonePool
	primaryID, peerID, backupID := pool.add(5), pool.add(5), pool.add(1)
	primary, peer, backup := pool.clones[primaryID], pool.clones[peerID], pool.clones[backupID]
	primary.client, peer.client, backup.client = &ssh.Client{}, &ssh.Client{}, &ssh.Client{}
	primary.active, peer.active = 5, 4
	pool.setMode(balancePriorityFailover)

	if got := pool.reserve(nil); got != peer {
		t.Fatal("did not choose the less busy clone in the highest tier")
	}
	primary.opening = maxPendingOpens
	peer.active = maxCloneFlows
	if got := pool.reserve(nil); got != backup {
		t.Fatal("did not fall back when the highest tier was saturated")
	}
	primary.opening = 0
	if got := pool.reserve(nil); got != primary {
		t.Fatal("did not return to the higher tier when it became available")
	}
	if got := pool.reserve(map[*sshClone]bool{primary: true}); got != backup {
		t.Fatal("did not fall back after excluding a previously tried clone")
	}
}

func TestLeastResponseTimeUsesFasterEWMA(t *testing.T) {
	var pool clonePool
	fast := &sshClone{id: 1, latencyMs: 20}
	steady := &sshClone{id: 2, latencyMs: 45}
	eligible := []*sshClone{fast, steady}
	pool.setMode(balanceLeastResponseTime)
	if got := pool.pick(eligible); got != fast {
		t.Fatal("did not use existing latency before the first response sample")
	}

	pool.recordOutcome(fast, 80*time.Millisecond, nil, true)
	if got := pool.pick(eligible); got != steady {
		t.Fatal("the recent slowdown did not change the least response time choice")
	}
	pool.setMode(balanceLowestLatency)
	if got := pool.pick(eligible); got != fast {
		t.Fatal("lowest latency did not retain its slower-moving average")
	}
	pool.setMode(balanceLeastResponseTime)
	steady.failureRate = 0.2
	if got := pool.pick(eligible); got != fast {
		t.Fatal("least response time did not account for transport failures")
	}
}
