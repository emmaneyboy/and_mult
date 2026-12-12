package sshpool

import (
	"testing"
	"time"

	"golang.org/x/crypto/ssh"
)

func TestWeightedRoundRobinKeepsRatio(t *testing.T) {
	var pool Pool
	first, second := pool.Add(3), pool.Add(1)
	pool.clones[first].client = &ssh.Client{}
	pool.clones[second].client = &ssh.Client{}
	pool.SetMode(int(balanceWeightedRoundRobin))
	counts := make(map[int64]int)
	for round := 0; round < 20; round++ {
		// Reapplying unchanged settings must not reset round-robin progress.
		pool.SetMode(int(balanceWeightedRoundRobin))
		pool.SetWeight(first, 3)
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
	var pool Pool
	fastID, wideID := pool.Add(1), pool.Add(4)
	fast, wide := pool.clones[fastID], pool.clones[wideID]
	fast.client, wide.client = &ssh.Client{}, &ssh.Client{}
	fast.latencyMs, wide.latencyMs = 20, 80
	fast.active, wide.active = 1, 3

	pool.SetMode(int(balanceWeightedLeastConnections))
	if clone := pool.reserve(nil); clone != wide {
		t.Fatalf("weighted least connections chose %v instead of the lighter relative load", clone)
	}
	pool.SetMode(int(balanceLowestLatency))
	if clone := pool.reserve(nil); clone != fast {
		t.Fatalf("lowest latency chose %v instead of the faster clone", clone)
	}
	if clone := pool.reserve(map[*sshClone]bool{fast: true}); clone != wide {
		t.Fatal("a clone already tried by this connection was selected again")
	}
	pool.Remove(fast.id)
	if clone := pool.reserve(nil); clone != wide {
		t.Fatal("a stopped clone was selected")
	}
}

func TestPowerOfTwoChoicesSamplesDistinctClones(t *testing.T) {
	var pool Pool
	pool.SetMode(int(balancePowerOfTwoChoices))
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
	var pool Pool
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
		pool.SetMode(int(test.mode))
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
	var pool Pool
	primaryID, peerID, backupID := pool.Add(5), pool.Add(5), pool.Add(1)
	primary, peer, backup := pool.clones[primaryID], pool.clones[peerID], pool.clones[backupID]
	primary.client, peer.client, backup.client = &ssh.Client{}, &ssh.Client{}, &ssh.Client{}
	primary.active, peer.active = 5, 4
	pool.SetMode(int(balancePriorityFailover))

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
	var pool Pool
	fast := &sshClone{id: 1, latencyMs: 20}
	steady := &sshClone{id: 2, latencyMs: 45}
	eligible := []*sshClone{fast, steady}
	pool.SetMode(int(balanceLeastResponseTime))
	if got := pool.pick(eligible); got != fast {
		t.Fatal("did not use existing latency before the first response sample")
	}

	pool.recordOutcome(fast, 80*time.Millisecond, nil, true)
	if got := pool.pick(eligible); got != steady {
		t.Fatal("the recent slowdown did not change the least response time choice")
	}
	pool.SetMode(int(balanceLowestLatency))
	if got := pool.pick(eligible); got != fast {
		t.Fatal("lowest latency did not retain its slower-moving average")
	}
	pool.SetMode(int(balanceLeastResponseTime))
	steady.failureRate = 0.2
	if got := pool.pick(eligible); got != fast {
		t.Fatal("least response time did not account for transport failures")
	}
}

func TestAdaptiveScore(t *testing.T) {
	baseline := sshClone{weight: 1, latencyMs: 200}
	weighted := baseline
	weighted.weight = 3
	if weighted.score() <= baseline.score() {
		t.Fatal("higher weight should improve a clone's score")
	}
	weighted.active = 4
	weighted.failureRate = 0.7
	weighted.latencyMs = 400
	if weighted.score() >= baseline.score() {
		t.Fatal("load, failures and latency should reduce a clone's score")
	}
}

func TestDesktopAdaptiveUsesDesktopScore(t *testing.T) {
	var pool Pool
	pool.SetMode(int(balanceDesktopAdaptive))
	lighter := &sshClone{id: 1, weight: 4, latencyMs: 50, failureRate: 0.2}
	busier := &sshClone{id: 2, weight: 1, active: 2, latencyMs: 250}
	if got := pool.pick([]*sshClone{lighter, busier}); got != lighter {
		t.Fatal("desktop Adaptive did not prefer the lower weighted-load and latency score")
	}

	unmeasured := &sshClone{weight: 1}
	if got, want := unmeasured.desktopAdaptiveScore(), 0.5*0.5+0.3*0.5; got != want {
		t.Fatalf("unmeasured latency score = %v, want %v", got, want)
	}
}

func TestDesktopRoundRobinCyclesEligibleClones(t *testing.T) {
	var pool Pool
	ids := []int64{pool.Add(1), pool.Add(1), pool.Add(1)}
	for _, id := range ids {
		pool.clones[id].client = &ssh.Client{}
	}
	pool.SetMode(int(balanceDesktopRoundRobin))
	want := []int64{ids[0], ids[1], ids[2], ids[0], ids[1]}
	for index, id := range want {
		got := pool.reserve(nil)
		if got == nil || got.id != id {
			t.Fatalf("selection %d = %v, want clone %d", index, got, id)
		}
		got.opening--
		pool.release(got)
	}
}

func TestDesktopLeastConnectionsIgnoresWeight(t *testing.T) {
	var pool Pool
	pool.SetMode(int(balanceDesktopLeastConnections))
	weighted := &sshClone{id: 1, weight: 100, active: 3}
	fewerConnections := &sshClone{id: 2, weight: 1, active: 1}
	if got := pool.pick([]*sshClone{weighted, fewerConnections}); got != fewerConnections {
		t.Fatal("desktop Least Connections considered clone weight")
	}
}

func TestDesktopLeastLatencyUsesActiveConnectionsAsTieBreaker(t *testing.T) {
	var pool Pool
	pool.SetMode(int(balanceDesktopLeastLatency))
	slower := &sshClone{id: 1, active: 0, latencyMs: 40}
	fastBusy := &sshClone{id: 2, active: 3, latencyMs: 20}
	fastIdle := &sshClone{id: 3, active: 1, latencyMs: 20}
	if got := pool.pick([]*sshClone{slower, fastBusy, fastIdle}); got != fastIdle {
		t.Fatal("desktop Least Latency did not choose the fastest clone with the fewest active connections")
	}

	unmeasuredBusy := &sshClone{id: 4, active: 2}
	unmeasuredIdle := &sshClone{id: 5, active: 0}
	if got := pool.pick([]*sshClone{unmeasuredBusy, unmeasuredIdle}); got != unmeasuredIdle {
		t.Fatal("desktop Least Latency did not use active connections when latency was unmeasured")
	}
}

func TestDesktopWeightedRoundRobinFollowsWeights(t *testing.T) {
	var pool Pool
	pool.SetMode(int(balanceDesktopWeightedRoundRobin))
	heavy := &sshClone{id: 1, weight: 3}
	light := &sshClone{id: 2, weight: 1}
	eligible := []*sshClone{heavy, light}
	counts := map[int64]int{}
	for range 40 {
		counts[pool.pick(eligible).id]++
	}
	if counts[heavy.id] != 30 || counts[light.id] != 10 {
		t.Fatalf("desktop weighted round robin selected clones in unexpected proportions: %v", counts)
	}

	changedWeight := &sshClone{id: 2, weight: 3}
	changed := []*sshClone{heavy, changedWeight}
	pool.pick(changed)
	if len(pool.desktopWeightedRoundRobin) != len(changed) ||
		pool.desktopWeightedRoundRobin[changedWeight.id].weight != changedWeight.weight {
		t.Fatal("desktop weighted round robin did not reset its state after membership or weight changes")
	}
}

func TestDesktopPowerOfTwoChoicesUsesActiveConnections(t *testing.T) {
	var pool Pool
	pool.SetMode(int(balanceDesktopPowerOfTwoChoices))
	idle := &sshClone{id: 1, weight: 1, latencyMs: 2_000}
	busy := &sshClone{id: 2, weight: 100, active: 1, latencyMs: 1}
	if got := pool.pick([]*sshClone{idle, busy}); got != idle {
		t.Fatal("desktop Power of Two Choices used weight or latency instead of active connections")
	}
}

func TestDrainingAndFlowLimitApplyToAllModes(t *testing.T) {
	var pool Pool
	defer pool.Close()
	id := pool.Add(1)
	clone := pool.clones[id]
	clone.client = &ssh.Client{}
	clone.maxFlows = 1
	for mode := balanceAdaptive; mode <= balanceDesktopPowerOfTwoChoices; mode++ {
		pool.SetMode(int(mode))
		if pool.reserve(nil) != clone || pool.reserve(nil) != nil {
			t.Fatalf("mode %d ignored the per-clone flow limit", mode)
		}
		pool.SetDraining(id, true)
		pool.release(clone)
		if pool.Stats(id).Drained {
			t.Fatal("a pending channel open was treated as drained")
		}
		clone.opening--
		if pool.reserve(nil) != nil || !pool.Stats(id).Drained {
			t.Fatalf("mode %d admitted traffic to a drained clone", mode)
		}
		pool.SetDraining(id, false)
	}
}

func TestNewModesFailOverWhileDrainingAndReadmitAfterCancel(t *testing.T) {
	modes := []balanceMode{
		balancePowerOfTwoChoices,
		balanceWeightedRandom,
		balancePriorityFailover,
		balanceRandom,
		balanceLeastResponseTime,
		balanceDesktopAdaptive,
		balanceDesktopRoundRobin,
		balanceDesktopLeastConnections,
		balanceDesktopLeastLatency,
		balanceDesktopWeightedRoundRobin,
		balanceDesktopPowerOfTwoChoices,
	}
	for _, mode := range modes {
		var pool Pool
		primaryID, secondaryID := pool.Add(5), pool.Add(1)
		primary, secondary := pool.clones[primaryID], pool.clones[secondaryID]
		primary.client, secondary.client = &ssh.Client{}, &ssh.Client{}
		pool.SetMode(int(mode))
		if !pool.SetDraining(primaryID, true) || pool.reserve(nil) != secondary {
			t.Fatalf("mode %d didn't route new traffic to the alternate clone", mode)
		}
		if !pool.SetDraining(primaryID, false) || pool.reserve(map[*sshClone]bool{secondary: true}) != primary {
			t.Fatalf("mode %d didn't readmit the clone after canceling drain", mode)
		}
		pool.Close()
	}
}

func TestPriorityAndResponseTimeBreakTiesByLeastRecentlyPicked(t *testing.T) {
	recent := &sshClone{id: 1, weight: 3, latencyMs: 40, lastPicked: 4}
	idle := &sshClone{id: 2, weight: 3, latencyMs: 40, lastPicked: 2}
	var pool Pool
	for _, mode := range []balanceMode{balancePriorityFailover, balanceLeastResponseTime} {
		pool.SetMode(int(mode))
		if pool.pick([]*sshClone{recent, idle}) != idle || pool.pick([]*sshClone{idle, recent}) != idle {
			t.Fatalf("mode %d didn't break ties by least recently picked", mode)
		}
	}
}

func TestDrainCancelsAnUnauthenticatedClone(t *testing.T) {
	var pool Pool
	defer pool.Close()
	id := pool.Add(1)
	if pool.SetDraining(id, true) || pool.clones[id].ctx.Err() == nil {
		t.Fatal("draining a clone without an authenticated session must cancel the handshake")
	}
	if pool.SetDraining(id, false) || pool.reserve(nil) != nil {
		t.Fatal("canceling drain must not revive a canceled handshake")
	}
}
