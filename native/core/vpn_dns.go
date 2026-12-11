package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"time"

	"golang.org/x/crypto/ssh"
	"www.bamsoftware.com/git/dnstt.git/dns"
)

// These are the virtual DNS addresses advertised by VpnService.
const (
	virtualDNS1 = "10.77.0.2"
	virtualDNS2 = "10.77.0.3"
)

type dnsUpstreams [2]string

func (d dnsUpstreams) lookup(host string) (string, bool) {
	switch host {
	case virtualDNS1:
		return d[0], true
	case virtualDNS2:
		return d[1], d[1] != ""
	default:
		return "", false
	}
}

func (d dnsUpstreams) probe(ctx context.Context, client *ssh.Client) (time.Duration, error) {
	lastErr := errors.New("no VPN DNS server configured")
	for _, address := range d {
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

// Serve only the DNS addresses advertised by VpnService. SSH transports TCP,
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
		if err != nil || d.Buffered() != 0 || destination.port != 53 {
			return
		}
		upstream, _ := p.dns.lookup(destination.address)
		if upstream == "" {
			return
		}
		query := make([]byte, size)
		if _, err := io.ReadFull(input, query); err != nil {
			return
		}
		answer := p.dnsAnswer(query, upstream)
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

func (p *proxyServer) dnsAnswer(query []byte, upstream string) []byte {
	msg, err := dns.MessageFromWireFormat(query)
	if err != nil || len(msg.Question) != 1 || msg.Flags&0xf800 != 0 {
		return nil
	}
	ctx, cancel := context.WithTimeout(p.ctx, 18*time.Second)
	defer cancel()
	answer := p.exchangeDNS(ctx, query, upstream)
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

func (p *proxyServer) exchangeDNS(ctx context.Context, query []byte, upstream string) []byte {
	conn, err := p.pool.dial(ctx, upstream)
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
