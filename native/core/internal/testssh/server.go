package testssh

import (
	"bytes"
	"crypto/ed25519"
	"crypto/rand"
	"errors"
	"io"
	"net"
	"strconv"
	"sync/atomic"
	"testing"

	"github.com/emmaneyboy/and_mult/native/core/internal/wire"
	"golang.org/x/crypto/ssh"
	"www.bamsoftware.com/git/dnstt.git/dns"
)

const (
	User     = "test-user"
	Password = "test-password-✓"
	DNS1     = "192.0.2.53:5353"
	DNS2     = "[2001:db8::53]:5354"
)

type Server struct {
	Address      string
	Fingerprint  string
	AuthAttempts atomic.Int32
	Algorithms   atomic.Pointer[ssh.NegotiatedAlgorithms]
	denied       atomic.Bool
}

func Start(t *testing.T, compression bool, authorizedKey ssh.PublicKey) *Server {
	t.Helper()
	_, private, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	signer, err := ssh.NewSignerFromKey(private)
	if err != nil {
		t.Fatal(err)
	}
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { listener.Close() })
	server := &Server{Address: listener.Addr().String(), Fingerprint: ssh.FingerprintSHA256(signer.PublicKey())}
	config := &ssh.ServerConfig{
		Config: ssh.Config{
			Ciphers:        []string{ssh.CipherAES256GCM, ssh.CipherChaCha20Poly1305},
			Compression:    compression,
			RekeyThreshold: 4096,
		},
		PasswordCallback: func(user ssh.ConnMetadata, password []byte) (*ssh.Permissions, error) {
			server.AuthAttempts.Add(1)
			if user.User() == User && string(password) == Password {
				return nil, nil
			}
			return nil, errors.New("invalid test credentials")
		},
	}
	if authorizedKey != nil {
		config.PublicKeyCallback = func(user ssh.ConnMetadata, key ssh.PublicKey) (*ssh.Permissions, error) {
			server.AuthAttempts.Add(1)
			if user.User() == User && bytes.Equal(key.Marshal(), authorizedKey.Marshal()) {
				return nil, nil
			}
			return nil, errors.New("invalid test key")
		}
	}
	config.AddHostKey(signer)
	go func() {
		for {
			client, err := listener.Accept()
			if err != nil {
				return
			}
			go server.serve(client, config)
		}
	}()
	return server
}

func (s *Server) serve(client net.Conn, config *ssh.ServerConfig) {
	defer client.Close()
	conn, channels, requests, err := ssh.NewServerConn(client, config)
	if err != nil {
		return
	}
	defer conn.Close()
	algorithms := conn.Conn.(ssh.AlgorithmsConnMetadata).Algorithms()
	s.Algorithms.Store(&algorithms)
	go ssh.DiscardRequests(requests)
	for request := range channels {
		var dest struct {
			Host       string
			Port       uint32
			OriginHost string
			OriginPort uint32
		}
		if request.ChannelType() != "direct-tcpip" || ssh.Unmarshal(request.ExtraData(), &dest) != nil {
			request.Reject(ssh.UnknownChannelType, "expected a TCP forwarding channel")
			continue
		}
		var dnsAnswerIP byte
		switch net.JoinHostPort(dest.Host, strconv.FormatUint(uint64(dest.Port), 10)) {
		case DNS1:
			dnsAnswerIP = 1
		case DNS2:
			dnsAnswerIP = 2
		}
		isEcho := dest.Port == 443 && (dest.Host == "echo.example" || (dest.Host == "failover.example" && s.denied.Swap(true)))
		if !isEcho && dnsAnswerIP == 0 {
			request.Reject(ssh.ConnectionFailed, "destination not available on this clone")
			continue
		}
		channel, incoming, err := request.Accept()
		if err == nil {
			go ssh.DiscardRequests(incoming)
			go func() {
				defer channel.Close()
				if dnsAnswerIP != 0 {
					serveDNS(channel, dnsAnswerIP)
				} else if data, err := io.ReadAll(channel); err == nil {
					wire.WriteAll(channel, data)
				}
			}()
		}
	}
}

func serveDNS(channel ssh.Channel, answerIP byte) {
	query, err := wire.ReadFrame16(channel)
	if err != nil {
		return
	}
	msg, err := dns.MessageFromWireFormat(query)
	if err != nil || len(msg.Question) != 1 {
		return
	}
	msg.Flags |= 0x8080
	msg.Answer = []dns.RR{{Name: msg.Question[0].Name, Type: 1, Class: dns.ClassIN, TTL: 60, Data: []byte{192, 0, 2, answerIP}}}
	if answer, err := msg.WireFormat(); err == nil {
		wire.WriteFrame16(channel, answer)
	}
}

func CheckAlgorithms(t *testing.T, algorithms ssh.NegotiatedAlgorithms, cipher, compression string) {
	t.Helper()
	for _, dir := range []ssh.DirectionAlgorithms{algorithms.Read, algorithms.Write} {
		if (cipher != "" && dir.Cipher != cipher) || dir.CompressionName() != compression {
			t.Fatalf("negotiated %s / %s, want %s / %s", dir.Cipher, dir.CompressionName(), cipher, compression)
		}
	}
}
