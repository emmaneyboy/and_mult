package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/binary"
	"io"
	"net"
	"time"
	"www.bamsoftware.com/git/dnstt.git/dns"
)

// Serve only the DNS address advertised by VpnService. SSH transports TCP,
// so forward these DNS datagrams as DNS-over-TCP via the selected SSH server.
func (p *proxyServer) serveDNS(conn *net.TCPConn, input *bufio.Reader) {
	for {
		conn.SetReadDeadline(time.Now().Add(65 * time.Second))
		var prefix [3]byte
		if _, err := io.ReadFull(input, prefix[:]); err != nil {
			return
		}
		size, headerLength := int(binary.BigEndian.Uint16(prefix[:2])), int(prefix[2])
		if headerLength < 5 || size > 4096 {
			return
		}
		header := make([]byte, headerLength-3)
		if _, err := io.ReadFull(input, header); err != nil {
			return
		}
		d := bufio.NewReader(bytes.NewReader(header))
		destination, err := readDestination(d)
		if err != nil || d.Buffered() != 0 || destination.String() != virtualDNS {
			return
		}
		query := make([]byte, size)
		if _, err := io.ReadFull(input, query); err != nil {
			return
		}
		answer := p.dnsAnswer(query)
		if answer == nil {
			continue
		}
		binary.BigEndian.PutUint16(prefix[:2], uint16(len(answer)))
		packet := append(prefix[:], header...)
		packet = append(packet, answer...)
		conn.SetWriteDeadline(time.Now().Add(5 * time.Second))
		if writeAll(conn, packet) != nil {
			return
		}
	}
}

func (p *proxyServer) dnsAnswer(query []byte) []byte {
	msg, err := dns.MessageFromWireFormat(query)
	if err != nil || len(msg.Question) != 1 || msg.Flags&0xf800 != 0 {
		return nil
	}
	ctx, cancel := context.WithTimeout(p.ctx, 18*time.Second)
	defer cancel()
	answer := p.exchangeDNS(ctx, query)
	if len(answer) < 12 || !bytes.Equal(answer[:2], query[:2]) || answer[2]&0x80 == 0 {
		// Report SERVFAIL over the tunnel. Never fall back to a direct DNS query.
		answer = nil
	}
	return fitDNSAnswer(msg, answer)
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

func (p *proxyServer) exchangeDNS(ctx context.Context, query []byte) []byte {
	conn, err := p.pool.dial(ctx, remoteDNS)
	if err != nil {
		return nil
	}
	result := make(chan []byte, 1)
	go func() {
		defer conn.release()
		defer conn.Close()
		stop := context.AfterFunc(ctx, func() { conn.Close() })
		defer stop()
		defer close(result)
		if writeFrame16(conn, query) != nil {
			return
		}
		if answer, err := readFrame16(conn); err == nil {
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
