package sshpool

import (
	"math"
	"math/rand/v2"
)

type balanceMode int

// These values match LoadBalancing.nativeValue in the Android app.
const (
	balanceAdaptive balanceMode = iota
	balanceWeightedLeastConnections
	balanceWeightedRoundRobin
	balanceLowestLatency
	balancePowerOfTwoChoices
	balanceWeightedRandom
	balancePriorityFailover
	balanceRandom
	balanceLeastResponseTime
	balanceDesktopAdaptive
	balanceDesktopRoundRobin
	balanceDesktopLeastConnections
	balanceDesktopLeastLatency
	balanceDesktopWeightedRoundRobin
	balanceDesktopPowerOfTwoChoices
)

type desktopWeightedRoundRobinState struct {
	weight  int
	current int64
}

func (p *Pool) SetMode(value int) {
	mode := balanceMode(value)
	p.mu.Lock()
	defer p.mu.Unlock()
	if mode < balanceAdaptive || mode > balanceDesktopPowerOfTwoChoices {
		mode = balanceAdaptive
	}
	if mode != p.mode {
		p.mode = mode
		p.resetRoundRobin()
		p.desktopRoundRobinIndex = 0
		p.desktopWeightedRoundRobin = nil
	}
}

func (p *Pool) resetRoundRobin() {
	for _, clone := range p.clones {
		clone.credit = 0
	}
}

func (c *sshClone) effectiveLatency() float64 {
	return max(1, c.latencyMs) / max(0.05, 1-c.failureRate)
}

func (c *sshClone) responseEstimate() float64 {
	if c.recentResponseMs == 0 {
		return max(1, c.latencyMs)
	}
	return c.recentResponseMs
}

// Give the newest measurement half the weight without changing the legacy latency EWMA.
// Called with the pool locked, before updating latencyMs for a channel open.
func (c *sshClone) recordResponseTime(sampleMs float64) {
	c.recentResponseMs = (c.responseEstimate() + sampleMs) / 2
}

func (c *sshClone) effectiveResponseTime() float64 {
	return c.responseEstimate() / max(0.05, 1-c.failureRate)
}

func (c *sshClone) score() float64 {
	return float64(c.weight) / (c.effectiveLatency() * float64(1+c.active))
}

func (c *sshClone) desktopAdaptiveScore() float64 {
	const latencyMidpointMilliseconds = 250.0
	projectedConnections := float64(c.active + 1)
	loadCost := projectedConnections / (projectedConnections + float64(c.weight))
	latency := c.latencyMs
	if latency == 0 {
		latency = latencyMidpointMilliseconds
	}
	latencyCost := latency / (latency + latencyMidpointMilliseconds)
	return 0.50*loadCost + 0.30*latencyCost + 0.20*c.failureRate
}

func (p *Pool) pickDesktopWeightedRoundRobin(eligible []*sshClone) *sshClone {
	states := p.desktopWeightedRoundRobin
	matches := len(states) == len(eligible)
	if matches {
		for _, clone := range eligible {
			state, ok := states[clone.id]
			if !ok || state.weight != clone.weight {
				matches = false
				break
			}
		}
	}
	if !matches {
		states = make(map[int64]desktopWeightedRoundRobinState, len(eligible))
		p.desktopWeightedRoundRobin = states
	}

	selected := eligible[0]
	highestCurrentWeight := int64(-1 << 63)
	var totalWeight int64
	for _, clone := range eligible {
		state := states[clone.id]
		state.weight = clone.weight
		state.current += int64(clone.weight)
		states[clone.id] = state
		totalWeight += int64(clone.weight)
		if state.current > highestCurrentWeight {
			selected = clone
			highestCurrentWeight = state.current
		}
	}
	selectedState := states[selected.id]
	selectedState.current -= totalWeight
	states[selected.id] = selectedState
	return selected
}

func (c *sshClone) pickedEarlier(other *sshClone) bool {
	if c.lastPicked == other.lastPicked {
		return c.id < other.id
	}
	return c.lastPicked < other.lastPicked
}

// pick runs with the pool locked. All methods share the same healthy candidates
// and the caller reserves the selected slot before releasing the lock.
func (p *Pool) pick(eligible []*sshClone) *sshClone {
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
	case balancePowerOfTwoChoices:
		if len(eligible) == 1 {
			return selected
		}
		first := rand.IntN(len(eligible))
		second := rand.IntN(len(eligible) - 1)
		if second >= first {
			second++ // Sample without replacement.
		}
		firstClone, secondClone := eligible[first], eligible[second]
		firstScore, secondScore := firstClone.score(), secondClone.score()
		if secondScore > firstScore || (secondScore == firstScore && secondClone.pickedEarlier(firstClone)) {
			return secondClone
		}
		return firstClone
	case balanceWeightedRandom:
		total := 0
		for _, clone := range eligible {
			total += clone.weight
		}
		ticket := rand.IntN(total)
		for _, clone := range eligible {
			if ticket < clone.weight {
				return clone
			}
			ticket -= clone.weight
		}
	case balancePriorityFailover:
		// Weight is the priority tier. Balance load within the highest eligible tier.
		for _, clone := range eligible[1:] {
			lighter := clone.active < selected.active || (clone.active == selected.active && clone.pickedEarlier(selected))
			if clone.weight > selected.weight || (clone.weight == selected.weight && lighter) {
				selected = clone
			}
		}
	case balanceRandom:
		return eligible[rand.IntN(len(eligible))]
	case balanceLeastResponseTime:
		best := selected.effectiveResponseTime()
		for _, clone := range eligible[1:] {
			response := clone.effectiveResponseTime()
			if response < best || (response == best && clone.pickedEarlier(selected)) {
				selected = clone
				best = response
			}
		}
	case balanceDesktopAdaptive:
		best := selected.desktopAdaptiveScore()
		for _, clone := range eligible[1:] {
			score := clone.desktopAdaptiveScore()
			if score < best {
				selected = clone
				best = score
			}
		}
	case balanceDesktopRoundRobin:
		index := p.desktopRoundRobinIndex % len(eligible)
		p.desktopRoundRobinIndex = (index + 1) % len(eligible)
		return eligible[index]
	case balanceDesktopLeastConnections:
		for _, clone := range eligible[1:] {
			if clone.active < selected.active {
				selected = clone
			}
		}
	case balanceDesktopLeastLatency:
		for _, clone := range eligible[1:] {
			latency, bestLatency := clone.latencyMs, selected.latencyMs
			if latency == 0 {
				latency = math.Inf(1)
			}
			if bestLatency == 0 {
				bestLatency = math.Inf(1)
			}
			if latency < bestLatency || (latency == bestLatency && clone.active < selected.active) {
				selected = clone
			}
		}
	case balanceDesktopWeightedRoundRobin:
		return p.pickDesktopWeightedRoundRobin(eligible)
	case balanceDesktopPowerOfTwoChoices:
		if len(eligible) == 1 {
			return selected
		}
		firstIndex := rand.IntN(len(eligible))
		secondIndex := rand.IntN(len(eligible) - 1)
		if secondIndex >= firstIndex {
			secondIndex++
		}
		first, second := eligible[firstIndex], eligible[secondIndex]
		if first.active <= second.active {
			return first
		}
		return second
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
