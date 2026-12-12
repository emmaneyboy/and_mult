package proxy

import (
	"bufio"
	"bytes"
	"context"
	"crypto/rand"
	"crypto/subtle"
	"encoding/base64"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"strconv"
	"time"

	"github.com/emmaneyboy/and_mult/native/core/internal/sshpool"
	"github.com/emmaneyboy/and_mult/native/core/internal/wire"
)

const (
	proxyUser     = "dnstt"
	socksConnect  = 1
	hevForwardUDP = 5
	maxClients    = 192
	authTimeout   = 10 * time.Second
	replyTimeout  = 40 * time.Second
	dialTimeout   = 35 * time.Second
)

var errAddressType = errors.New("unsupported SOCKS address type")

type Server struct {
	listener *net.TCPListener
	ctx      context.Context
	cancel   context.CancelFunc
	pool     *sshpool.Pool
	dns      DNSUpstreams
	password string
	done     chan struct{}
}

func Start(addr string, pool *sshpool.Pool, dns DNSUpstreams) (*Server, error) {
	listenAddr, err := net.ResolveTCPAddr("tcp4", addr)
	if err != nil {
		return nil, err
	}
	listener, err := net.ListenTCP("tcp4", listenAddr)
	if err != nil {
		return nil, err
	}
	var key [24]byte
	rand.Read(key[:])
	password := base64.RawURLEncoding.EncodeToString(key[:])
	clear(key[:])
	ctx, cancel := context.WithCancel(context.Background())
	server := &Server{
		listener: listener, ctx: ctx, cancel: cancel, pool: pool, dns: dns,
		password: password,
		done:     make(chan struct{}),
	}
	go server.serve()
	return server, nil
}

func (p *Server) Password() string { return p.password }

func (p *Server) Running() bool { return p.ctx.Err() == nil }

func (p *Server) Close() {
	p.cancel()
	p.listener.Close()
	<-p.done
}

func (p *Server) serve() {
	defer close(p.done)
	defer p.listener.Close()
	defer p.cancel()
	slots := make(chan struct{}, maxClients)
	for {
		conn, err := p.listener.AcceptTCP()
		if err != nil {
			return
		}
		select {
		case slots <- struct{}{}:
			go func() {
				defer func() { <-slots }()
				defer conn.Close()
				stop := context.AfterFunc(p.ctx, func() { conn.Close() })
				defer stop()
				p.handle(conn)
			}()
		default:
			conn.Close()
		}
	}
}

func (p *Server) handle(conn *net.TCPConn) {
	conn.SetDeadline(time.Now().Add(authTimeout))
	input := bufio.NewReader(conn)
	if !p.authenticate(input, conn) {
		return
	}
	var request [3]byte
	if _, err := io.ReadFull(input, request[:]); err != nil || request[0] != 5 || request[2] != 0 {
		return
	}
	destination, err := readDestination(input)
	if err != nil {
		if errors.Is(err, errAddressType) {
			socksReply(conn, 8)
		}
		return
	}
	conn.SetReadDeadline(time.Time{})
	conn.SetWriteDeadline(time.Now().Add(replyTimeout))
	switch request[1] {
	case socksConnect:
		p.connect(conn, input, destination)
	case hevForwardUDP:
		// Hev uses this command to carry UDP frames on the same TCP socket.
		if socksReply(conn, 0) == nil {
			p.serveDNS(conn, input)
		}
	default:
		socksReply(conn, 7)
	}
}

func (p *Server) authenticate(input *bufio.Reader, output io.Writer) bool {
	var greeting [2]byte
	if _, err := io.ReadFull(input, greeting[:]); err != nil || greeting[0] != 5 {
		return false
	}
	methods := make([]byte, greeting[1])
	if _, err := io.ReadFull(input, methods); err != nil {
		return false
	}
	if !bytes.Contains(methods, []byte{2}) {
		wire.WriteAll(output, []byte{5, 0xff})
		return false
	}
	if wire.WriteAll(output, []byte{5, 2}) != nil {
		return false
	}
	version, err := input.ReadByte()
	if err != nil || version != 1 {
		return false
	}
	user, err := readShortString(input)
	if err != nil {
		return false
	}
	password, err := readShortString(input)
	defer clear(password)
	if err != nil {
		return false
	}
	if string(user) != proxyUser || subtle.ConstantTimeCompare(password, []byte(p.password)) != 1 {
		wire.WriteAll(output, []byte{1, 1})
		return false
	}
	return wire.WriteAll(output, []byte{1, 0}) == nil
}

func readShortString(input *bufio.Reader) ([]byte, error) {
	length, err := input.ReadByte()
	if err != nil {
		return nil, err
	}
	buf := make([]byte, length)
	_, err = io.ReadFull(input, buf)
	return buf, err
}

type socksDestination struct {
	address string
	port    uint16
}

func (d socksDestination) String() string {
	return net.JoinHostPort(d.address, strconv.Itoa(int(d.port)))
}

func readDestination(input *bufio.Reader) (socksDestination, error) {
	var d socksDestination
	kind, err := input.ReadByte()
	if err != nil {
		return d, err
	}
	switch kind {
	case 1, 4:
		ip := make(net.IP, net.IPv4len)
		if kind == 4 {
			ip = make(net.IP, net.IPv6len)
		}
		if _, err := io.ReadFull(input, ip); err != nil {
			return d, err
		}
		d.address = ip.String()
	case 3:
		host, err := readShortString(input)
		if err != nil {
			return d, err
		}
		if len(host) == 0 || bytes.ContainsAny(host, "\x00:/\\%[] \r\n\t") {
			return d, errAddressType
		}
		d.address = string(host)
	default:
		return d, errAddressType
	}
	var port [2]byte
	_, err = io.ReadFull(input, port[:])
	d.port = binary.BigEndian.Uint16(port[:])
	return d, err
}

func socksReply(w io.Writer, result byte) error {
	return wire.WriteAll(w, []byte{5, result, 0, 1, 0, 0, 0, 0, 0, 0})
}

func (p *Server) connect(conn *net.TCPConn, input *bufio.Reader, destination socksDestination) {
	if destination.port == 0 {
		socksReply(conn, 1)
		return
	}
	if destination.port == 53 && (destination.address == virtualDNS1 || destination.address == virtualDNS2) {
		upstreams := p.dns.candidates(destination.address)
		if len(upstreams) == 0 {
			socksReply(conn, 2)
			return
		}
		if socksReply(conn, 0) == nil {
			p.serveDNSTCP(conn, input, upstreams)
		}
		return
	}
	address := destination.String()
	ctx, cancel := context.WithTimeout(p.ctx, dialTimeout)
	defer cancel()
	remote, err := p.pool.Dial(ctx, address)
	if err != nil {
		socksReply(conn, 4)
		return
	}
	defer remote.Close()
	stop := context.AfterFunc(remote.Context(), func() { conn.Close() })
	defer stop()
	if socksReply(conn, 0) != nil {
		return
	}
	conn.SetDeadline(time.Time{})
	relayTCP(conn, input, remote)
}

func relayTCP(local *net.TCPConn, input io.Reader, remote *sshpool.Upstream) {
	done := make(chan struct{})
	go func() {
		defer close(done)
		if _, err := io.Copy(remote, input); err == nil {
			remote.CloseWrite()
		} else {
			local.Close()
			remote.Close()
		}
	}()
	if _, err := io.Copy(local, remote); err == nil {
		local.CloseWrite()
	} else {
		local.Close()
		remote.Close()
	}
	<-done
}

