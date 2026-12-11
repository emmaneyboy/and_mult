package dnstt

import (
	"crypto/rand"
	"encoding/base32"
	"encoding/binary"
	"net"
	"strings"
	"sync"
	"time"

	"www.bamsoftware.com/git/dnstt.git/dns"
	"www.bamsoftware.com/git/dnstt.git/turbotunnel"
)

// The client-side DNS framing and polling follow upstream dnstt (CC0-1.0).
// Each clone owns its client ID, packet queues, and connected UDP socket.
const (
	queryPadding      = 3
	pollPadding       = 8
	pollQueueSize     = 16
	maxDNSPacket      = 4096
	maxPayloadMarker = 224
	firstPollDelay    = 500 * time.Millisecond
	maxPollDelay      = 10 * time.Second
	udpWriteTimeout   = time.Second
)

var queryEncoding = base32.StdEncoding.WithPadding(base32.NoPadding)

type dnsTransport struct {
	*turbotunnel.QueuePacketConn
	udp    *net.UDPConn
	peer   net.Addr
	domain dns.Name
	id     turbotunnel.ClientID
	poll   chan struct{}
	done   chan struct{}
	once   sync.Once
}

func newDNSTransport(udp *net.UDPConn, domain dns.Name) *dnsTransport {
	id := turbotunnel.NewClientID()
	t := &dnsTransport{
		QueuePacketConn: turbotunnel.NewQueuePacketConn(id, 0),
		udp:             udp,
		peer:            udp.RemoteAddr(),
		domain:          domain,
		id:              id,
		poll:            make(chan struct{}, pollQueueSize),
		done:            make(chan struct{}),
	}
	go t.receive()
	go t.send()
	return t
}

func (t *dnsTransport) Close() error {
	t.once.Do(func() {
		close(t.done)
		t.QueuePacketConn.Close()
		t.udp.Close()
	})
	return nil
}

func (t *dnsTransport) receive() {
	defer t.Close()
	var buf [maxDNSPacket]byte
	for {
		n, err := t.udp.Read(buf[:])
		if err != nil {
			return
		}
		msg, err := dns.MessageFromWireFormat(buf[:n])
		if err != nil || msg.Flags&0x8000 == 0 || msg.Rcode() != dns.RcodeNoError || len(msg.Answer) != 1 {
			continue
		}
		answer := msg.Answer[0]
		if _, ok := answer.Name.TrimSuffix(t.domain); !ok || answer.Type != dns.RRTypeTXT {
			continue
		}
		payload, err := dns.DecodeRDataTXT(answer.Data)
		if err != nil {
			continue
		}
		gotPacket := false
		for len(payload) >= 2 {
			size := int(binary.BigEndian.Uint16(payload))
			payload = payload[2:]
			if len(payload) < size {
				break
			}
			t.QueueIncoming(payload[:size], t.peer)
			payload = payload[size:]
			gotPacket = true
		}
		if gotPacket {
			select {
			case t.poll <- struct{}{}:
			default:
			}
		}
	}
}

func (t *dnsTransport) send() {
	delay := firstPollDelay
	timer := time.NewTimer(delay)
	defer timer.Stop()
	queue := t.OutgoingQueue(t.peer)
	for {
		// Give closure and queued data priority over polls.
		select {
		case <-t.done:
			return
		default:
		}
		var pkt []byte
		nextDelay := firstPollDelay
		select {
		case pkt = <-queue:
		default:
			select {
			case <-t.done:
				return
			case pkt = <-queue:
			case <-t.poll:
			case <-timer.C:
				nextDelay = min(delay*2, maxPollDelay)
			}
		}
		if len(pkt) != 0 {
			select {
			case <-t.poll:
			default:
			}
		}
		if query := t.query(pkt); query != nil {
			// KCP retransmits on loss. A temporary write failure must not kill the clone.
			t.udp.SetWriteDeadline(time.Now().Add(udpWriteTimeout))
			t.udp.Write(query)
		}
		delay = nextDelay
		timer.Reset(delay)
	}
}

func (t *dnsTransport) query(packet []byte) []byte {
	if len(packet) >= maxPayloadMarker {
		return nil
	}
	padSize := queryPadding
	if len(packet) == 0 {
		padSize = pollPadding
	}
	var random [10]byte
	rand.Read(random[:])
	encoded := append([]byte{}, t.id[:]...)
	encoded = append(encoded, byte(maxPayloadMarker+padSize))
	encoded = append(encoded, random[2:2+padSize]...)
	if len(packet) != 0 {
		encoded = append(encoded, byte(len(packet)))
		encoded = append(encoded, packet...)
	}
	nameData := []byte(strings.ToLower(queryEncoding.EncodeToString(encoded)))
	labels := make([][]byte, 0, len(t.domain)+4)
	for len(nameData) != 0 {
		size := min(63, len(nameData))
		labels = append(labels, nameData[:size])
		nameData = nameData[size:]
	}
	name, err := dns.NewName(append(labels, t.domain...))
	if err != nil {
		return nil
	}
	msg := dns.Message{
		ID:         binary.BigEndian.Uint16(random[:2]),
		Flags:      0x0100, // Recursion desired.
		Question:   []dns.Question{{Name: name, Type: dns.RRTypeTXT, Class: dns.ClassIN}},
		Additional: []dns.RR{{Name: dns.Name{}, Type: dns.RRTypeOPT, Class: maxDNSPacket}},
	}
	wire, _ := msg.WireFormat()
	return wire
}
