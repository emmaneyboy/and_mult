package main

import (
	"context"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"time"

	"github.com/flynn/noise"
	"github.com/xtaci/kcp-go/v5"
	"github.com/xtaci/smux"
	"www.bamsoftware.com/git/dnstt.git/dns"
	dnsttNoise "www.bamsoftware.com/git/dnstt.git/noise"
	"www.bamsoftware.com/git/dnstt.git/turbotunnel"
)

var errDNSTTConfig = errors.New("invalid dnstt configuration")

type dnsttSession struct {
	packets *dnsTransport
	kcp     *kcp.UDPSession
	mux     *smux.Session
}

func (s *dnsttSession) abort() {
	s.packets.Close()
	s.kcp.Close()
}

func (s *dnsttSession) close() {
	s.abort()
	s.mux.Close()
}

// Establish upstream dnstt's KCP -> Noise NK -> smux v2 stack. Wrap Noise
// messages synchronously so closing KCP also interrupts the decrypted reader.
func openDNSTT(ctx context.Context, udp *net.UDPConn, host, publicKey string) (*dnsttSession, error) {
	domain, err := dns.ParseName(host)
	if err != nil || len(domain) == 0 {
		udp.Close()
		return nil, errDNSTTConfig
	}
	capacity := 254
	for _, label := range domain {
		capacity -= len(label) + 1
	}
	mtu := capacity*63/64*5/8 - 8 - 1 - queryPadding - 1
	key, err := dnsttNoise.DecodeKey(publicKey)
	if err != nil || mtu < 80 {
		udp.Close()
		return nil, errDNSTTConfig
	}
	packets := newDNSTransport(udp, domain)
	kcpConn, err := kcp.NewConn2(packets.peer, nil, 0, 0, packets)
	if err != nil {
		packets.Close()
		return nil, err
	}
	session := &dnsttSession{packets: packets, kcp: kcpConn}
	stopAbort := context.AfterFunc(ctx, session.abort)
	defer stopAbort()
	kcpConn.SetStreamMode(true)
	kcpConn.SetNoDelay(0, 0, 0, 1)
	kcpConn.SetWindowSize(turbotunnel.QueueSize/2, turbotunnel.QueueSize/2)
	if !kcpConn.SetMtu(mtu) {
		session.abort()
		return nil, errDNSTTConfig
	}
	secured, err := openNoise(kcpConn, key)
	if err != nil {
		session.abort()
		return nil, err
	}
	cfg := smux.DefaultConfig()
	cfg.Version = 2
	cfg.KeepAliveTimeout = 2 * time.Minute
	cfg.MaxStreamBuffer = 1024 * 1024
	session.mux, err = smux.Client(secured, cfg)
	if err != nil {
		session.abort()
		return nil, err
	}
	if ctx.Err() != nil {
		session.close()
		return nil, ctx.Err()
	}
	return session, nil
}

// Noise framing follows dnstt's CC0-1.0 noise package. smux uses one reader
// and one writer, each with a separate cipher state.
type noiseConn struct {
	net.Conn
	send, receive *noise.CipherState
	pending       []byte
}

func openNoise(conn net.Conn, key []byte) (*noiseConn, error) {
	hs, err := noise.NewHandshakeState(noise.Config{
		CipherSuite: noise.NewCipherSuite(noise.DH25519, noise.CipherChaChaPoly, noise.HashBLAKE2s),
		Pattern:     noise.HandshakeNK,
		Initiator:   true,
		Prologue:    []byte("dnstt 2020-04-13"),
		PeerStatic:  key,
	})
	if err != nil {
		return nil, err
	}
	request, _, _, err := hs.WriteMessage(nil, nil)
	if err != nil {
		return nil, err
	}
	if err := writeFrame16(conn, request); err != nil {
		return nil, err
	}
	response, err := readFrame16(conn)
	if err != nil {
		return nil, err
	}
	payload, send, receive, err := hs.ReadMessage(nil, response)
	if err != nil {
		return nil, err
	}
	if len(payload) != 0 {
		return nil, errors.New("unexpected dnstt handshake payload")
	}
	return &noiseConn{Conn: conn, send: send, receive: receive}, nil
}

func (c *noiseConn) Read(buf []byte) (int, error) {
	if len(buf) == 0 {
		return 0, nil
	}
	for len(c.pending) == 0 {
		frame, err := readFrame16(c.Conn)
		if err != nil {
			return 0, err
		}
		c.pending, err = c.receive.Decrypt(frame[:0], nil, frame)
		if err != nil {
			return 0, err
		}
	}
	n := copy(buf, c.pending)
	c.pending = c.pending[n:]
	return n, nil
}

func (c *noiseConn) Write(buf []byte) (int, error) {
	total := 0
	for len(buf) != 0 {
		n := min(len(buf), 4096)
		frame, err := c.send.Encrypt(nil, nil, buf[:n])
		if err != nil {
			return total, err
		}
		if err := writeFrame16(c.Conn, frame); err != nil {
			return total, err
		}
		total += n
		buf = buf[n:]
	}
	return total, nil
}

func writeFrame16(w io.Writer, data []byte) error {
	if len(data) > 65535 {
		return errors.New("frame too large")
	}
	frame := binary.BigEndian.AppendUint16(make([]byte, 0, 2+len(data)), uint16(len(data)))
	frame = append(frame, data...)
	return writeAll(w, frame)
}

func readFrame16(r io.Reader) ([]byte, error) {
	var header [2]byte
	if _, err := io.ReadFull(r, header[:]); err != nil {
		return nil, err
	}
	data := make([]byte, binary.BigEndian.Uint16(header[:]))
	_, err := io.ReadFull(r, data)
	return data, err
}

func writeAll(w io.Writer, data []byte) error {
	n, err := w.Write(data)
	if err == nil && n != len(data) {
		return io.ErrShortWrite
	}
	return err
}
