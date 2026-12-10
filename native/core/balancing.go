package main

import "math/rand/v2"

type balanceMode int

// These values match LoadBalancing.nativeValue in the Android app.
const (
	balanceAdaptive balanceMode = iota
	balanceWeightedLeastConnections
	balanceWeightedRoundRobin
	balanceLowestLatency
)

func (p *clonePool) setMode(mode balanceMode) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if mode < balanceAdaptive || mode > balanceLowestLatency {
		mode = balanceAdaptive
	}
	if mode != p.mode {
		p.mode = mode
		p.resetRoundRobin()
	}
}

func (p *clonePool) resetRoundRobin() {
	for _, clone := range p.clones {
		clone.credit = 0
	}
}

func (c *sshClone) effectiveLatency() float64 {
	return max(1, c.latencyMs) / max(0.05, 1-c.failureRate)
}

func (c *sshClone) score() float64 {
	return float64(c.weight) / (c.effectiveLatency() * float64(1+c.active))
}

func (c *sshClone) pickedEarlier(other *sshClone) bool {
	if c.lastPicked == other.lastPicked {
		return c.id < other.id
	}
	return c.lastPicked < other.lastPicked
}

// pick runs with the pool locked. All methods share the same healthy candidates
// and the caller reserves the selected slot before releasing the lock.
func (p *clonePool) pick(eligible []*sshClone) *sshClone {
	selected := eligible[0]
	switch p.mode {
	case balanceWeightedLeastConnections:
		for _, clone := range eligible[1:] {
			left := (clone.active + 1) * selected.weight
			right := (selected.active + 1) * clone.weight
			if left < right || (left == right && clone.pickedEarlier(selected)) {
				selected = clone
			}
		}
	case balanceWeightedRoundRobin:
		// Smooth weighted round robin interleaves the available clones instead of
		// sending a burst of weight consecutive connections to each one.
		total := 0
		for _, clone := range eligible {
			clone.credit += clone.weight
			total += clone.weight
			if clone.credit > selected.credit || (clone.credit == selected.credit && clone.pickedEarlier(selected)) {
				selected = clone
			}
		}
		selected.credit -= total
	case balanceLowestLatency:
		for _, clone := range eligible[1:] {
			latency, best := clone.effectiveLatency(), selected.effectiveLatency()
			if latency < best || (latency == best && clone.pickedEarlier(selected)) {
				selected = clone
			}
		}
	default:
		// Weighted sampling matches the original adaptive scheduler.
		total := selected.score()
		for _, clone := range eligible[1:] {
			weight := clone.score()
			total += weight
			if rand.Float64()*total < weight {
				selected = clone
			}
		}
	}
	return selected
}
