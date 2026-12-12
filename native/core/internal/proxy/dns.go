package proxy

import (
	"bufio"
	"bytes"
	"context"
	"encoding/binary"
	"io"
	"net"
	"time"

	"github.com/emmaneyboy/and_mult/native/core/internal/wire"
	"www.bamsoftware.com/git/dnstt.git/dns"
)

// These are the virtual DNS addresses advertised by VpnService.
const (
	virtualDNS1        = "10.77.0.2"
	virtualDNS2        = "10.77.0.3"
	dnsIdleTimeout     = 65 * time.Second
	dnsWriteTimeout    = 5 * time.Second
	dnsExchangeTimeout = 18 * time.Second
	dnsAttemptTimeout  = 4 * time.Second
	dnsRetryDelay      = 100 * time.Millisecond
	dnsAttempts        = 2
	maxDNSQuery        = 4096
)

type DNSUpstreams [2]string

func (d DNSUpstreams) candidates(host string) []string {
	var candidates []string
	switch host {
	case virtualDNS1:
		candidates = append(candidates, d[0], d[1])
	case virtualDNS2:
		candidates = append(candidates, d[1], d[0])
	default:
		candidates = append(candidates, d[0], d[1])
	}
	unique := candidates[:0]
	seen := make(map[string]bool, len(candidates))
	for _, upstream := range candidates {
		if upstream != "" && !seen[upstream] {
			seen[upstream] = true
			unique = append(unique, upstream)
		}
	}
	return unique
}

// SSH transports TCP, so forward DNS datagrams as DNS-over-TCP via the selected SSH server.
func (p *Server) serveDNS(conn *net.TCPConn, input *bufio.Reader) {
	for {
		conn.SetReadDeadline(time.Now().Add(dnsIdleTimeout))
		var prefix [3]byte
		if _, err := io.ReadFull(input, prefix[:]); err != nil {
			return
		}
		size, headerLength := int(binary.BigEndian.Uint16(prefix[:2])), int(prefix[2])
		if headerLength < 5 || size > maxDNSQuery {
			return
		}
		header := make([]byte, headerLength-3)
		if _, err := io.ReadFull(input, header); err != nil {
			return
		}
		d := bufio.NewReader(bytes.NewReader(header))
		destination, err := readDestination(d)
		if err != nil || d.Buffered() != 0 || destination.port != 53 {
			return
		}
		upstreams := p.dns.candidates(destination.address)
		if len(upstreams) == 0 {
			return
		}
		query := make([]byte, size)
		if _, err := io.ReadFull(input, query); err != nil {
			return
		}
		answer := p.dnsAnswer(query, upstreams)
		if answer == nil {
			continue
		}
		binary.BigEndian.PutUint16(prefix[:2], uint16(len(answer)))
		packet := append(prefix[:], header...)
		packet = append(packet, answer...)
		conn.SetWriteDeadline(time.Now().Add(dnsWriteTimeout))
		if wire.WriteAll(conn, packet) != nil {
			return
		}
	}
}

func (p *Server) dnsAnswer(query []byte, upstreams []string) []byte {
	msg, err := dns.MessageFromWireFormat(query)
	if err != nil || len(msg.Question) != 1 || msg.Flags&0xf800 != 0 {
		return nil
	}
	ctx, cancel := context.WithTimeout(p.ctx, dnsExchangeTimeout)
	defer cancel()
	return fitDNSAnswer(msg, p.exchangeDNSFallback(ctx, query, upstreams))
}

func (p *Server) dnsTCPAnswer(query []byte, upstreams []string) []byte {
	msg, err := dns.MessageFromWireFormat(query)
	if err != nil || len(msg.Question) != 1 || msg.Flags&0xf800 != 0 {
		return nil
	}
	ctx, cancel := context.WithTimeout(p.ctx, dnsExchangeTimeout)
	defer cancel()
	answer := p.exchangeDNSFallback(ctx, query, upstreams)
	if len(answer) == 0 {
		return fitDNSAnswer(msg, nil)
	}
	return answer
}

func (p *Server) exchangeDNSFallback(ctx context.Context, query []byte, upstreams []string) []byte {
	var lastAnswer []byte
	attempts := 1
	if len(upstreams) == 1 {
		attempts = dnsAttempts
	}
	for attempt := 0; attempt < attempts; attempt++ {
		if attempt != 0 {
			timer := time.NewTimer(dnsRetryDelay)
			select {
			case <-ctx.Done():
				timer.Stop()
				return lastAnswer
			case <-timer.C:
			}
		}
		for _, upstream := range upstreams {
			attemptCtx, cancel := context.WithTimeout(ctx, dnsAttemptTimeout)
			answer := p.exchangeDNS(attemptCtx, query, upstream)
			cancel()
			if len(answer) < 12 || !bytes.Equal(answer[:2], query[:2]) || answer[2]&0x80 == 0 {
				continue
			}
			lastAnswer = answer
			if dnsResponseNeedsFallback(answer) {
				continue
			}
			return answer
		}
	}
	return lastAnswer
}

func dnsResponseNeedsFallback(answer []byte) bool {
	if len(answer) < 4 {
		return false
	}
	rcode := answer[3] & 0x0f
	return rcode == 2 || rcode == 5 // SERVFAIL or REFUSED
}

func (p *Server) serveDNSTCP(conn *net.TCPConn, input *bufio.Reader, upstreams []string) {
	for {
		conn.SetReadDeadline(time.Now().Add(dnsIdleTimeout))
		var prefix [2]byte
		if _, err := io.ReadFull(input, prefix[:]); err != nil {
			return
		}
		size := int(binary.BigEndian.Uint16(prefix[:]))
		if size < 12 || size > maxDNSQuery {
			return
		}
		query := make([]byte, size)
		if _, err := io.ReadFull(input, query); err != nil {
			return
		}
		answer := p.dnsTCPAnswer(query, upstreams)
		if answer == nil {
			return
		}
		binary.BigEndian.PutUint16(prefix[:], uint16(len(answer)))
		conn.SetWriteDeadline(time.Now().Add(dnsWriteTimeout))
		if wire.WriteAll(conn, append(prefix[:], answer...)) != nil {
			return
		}
	}
}

func fitDNSAnswer(query dns.Message, answer []byte) []byte {
	limit := 512
	for _, record := range query.Additional {
		if record.Type == dns.RRTypeOPT {
			limit = max(512, min(1232, int(record.Class)))
			break
		}
	}
	if len(answer) != 0 && len(answer) <= limit {
		return answer
	}
	flags := uint16(0x8082) | query.Flags&0x0110 // QR, RA, SERVFAIL, requested RD/CD.
	if len(answer) != 0 {
		flags = binary.BigEndian.Uint16(answer[2:4]) | 0x0200 // TC triggers TCP retry.
	}
	reply := dns.Message{ID: query.ID, Flags: flags, Question: query.Question}
	wire, _ := reply.WireFormat()
	return wire
}

func (p *Server) exchangeDNS(ctx context.Context, query []byte, upstream string) []byte {
	conn, err := p.pool.Dial(ctx, upstream)
	if err != nil {
		return nil
	}
	result := make(chan []byte, 1)
	go func() {
		defer conn.Close()
		stop := context.AfterFunc(ctx, func() { conn.Close() })
		defer stop()
		defer close(result)
		if wire.WriteFrame16(conn, query) != nil {
			return
		}
		if answer, err := wire.ReadFrame16(conn); err == nil {
			result <- answer
		}
	}()
	select {
	case answer := <-result:
		return answer
	case <-ctx.Done():
		return nil
	}
}
