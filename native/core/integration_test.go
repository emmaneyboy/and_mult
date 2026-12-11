package main

import (
	"bufio"
	"bytes"
	"crypto/ed25519"
	"crypto/rand"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"os"
	"os/exec"
	"strconv"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"golang.org/x/crypto/ssh"
	"www.bamsoftware.com/git/dnstt.git/dns"
	"www.bamsoftware.com/git/dnstt.git/noise"
)

const (
	testHost = "t.example"
	testUser = "test-user"
	testPass = "test-password-✓"
	testDNS1 = "192.0.2.53:5353"
	testDNS2 = "[2001:db8::53]:5354"
)

func TestDNSTTToSOCKS(t *testing.T) {
	binaryPath := os.Getenv("DNSTT_SERVER")
	if binaryPath == "" {
		t.Skip("DNSTT_SERVER is set by Android CI")
	}
	sshEndpoint, fingerprint, authAttempts := startTestSSH(t, true)
	resolver, key := startTestDNSTT(t, binaryPath, sshEndpoint)
	var pool clonePool
	dnsServers := dnsUpstreams{testDNS1, testDNS2}
	config := cloneConfig{Host: testHost, DNSTTKey: key, Username: testUser, Password: testPass}
	start := func(config cloneConfig, expected string) int64 {
		t.Helper()
		id := pool.add(1)
		t.Cleanup(func() { pool.remove(id) })
		udp, err := net.DialUDP("udp4", nil, resolver)
		if err != nil {
			t.Fatal(err)
		}
		if status := pool.connect(id, udp, config, dnsServers); status != expected {
			t.Fatalf("connect status = %q, want %q", status, expected)
		}
		return id
	}
	start(config, "trust:"+fingerprint)
	config.Fingerprint = "SHA256:previous-key"
	start(config, "changed")
	if authAttempts.Load() != 0 {
		t.Fatal("SSH received a password before host identity was trusted")
	}
	config.Fingerprint = fingerprint
	wrongLogin := config
	wrongLogin.Password = "wrong"
	start(wrongLogin, "auth")
	unsupportedCipher := config
	unsupportedCipher.Cipher = ssh.CipherAES128CTR
	start(unsupportedCipher, "algorithms")
	first := start(config, "ok")
	checkSSHTransport(t, pool.clones[first].client, ssh.CipherAES256GCM, "none")

	proxy, err := startProxy("127.0.0.1:0", &pool, dnsServers)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(proxy.close)
	request := append([]byte{5, socksConnect, 0, 3, 12}, []byte("echo.example")...)
	request = binary.BigEndian.AppendUint16(request, 443)
	retained := socksRequest(t, proxy, request, 0)
	pool.setMode(balanceWeightedLeastConnections)
	second := start(config, "ok")
	pool.remove(second)
	if pool.stats(first) == nil {
		t.Fatal("stopping one clone stopped the other")
	}
	checkEcho(t, retained, []byte("connection survives switching modes and stopping its neighbor"))

	compressed := config
	compressed.Cipher = ssh.CipherChaCha20Poly1305
	compressed.Compression = true
	third := start(compressed, "ok")
	checkSSHTransport(t, pool.clones[third].client, ssh.CipherChaCha20Poly1305, "zlib@openssh.com")
	pool.setMode(balanceWeightedRoundRobin)
	// Force the SSH server to deny the first channel open for this destination.
	// A successful reply requires the balancer to try the other live clone.
	failover := append([]byte{5, socksConnect, 0, 3, 16}, []byte("failover.example")...)
	failover = binary.BigEndian.AppendUint16(failover, 443)
	checkEcho(t, socksRequest(t, proxy, failover, 0), []byte("retry a new flow"))
	pool.remove(first)
	if pool.stats(third) == nil {
		t.Fatal("replacement clone is missing")
	}
	checkEcho(t, socksRequest(t, proxy, request, 0), bytes.Repeat([]byte("compressed traffic on the remaining clone\n"), 128))

	dnsConn := socksRequest(t, proxy, []byte{5, hevForwardUDP, 0, 1, 0, 0, 0, 0, 0, 0}, 0)
	defer dnsConn.Close()
	name, _ := dns.ParseName("example.com")
	query := dns.Message{ID: 42, Flags: 0x0100, Question: []dns.Question{{Name: name, Type: 1, Class: dns.ClassIN}}}
	wire, err := query.WireFormat()
	if err != nil {
		t.Fatal(err)
	}
	for _, resolver := range []struct{ virtualIP, answerIP byte }{{2, 1}, {3, 2}} {
		destination := []byte{1, 10, 77, 0, resolver.virtualIP, 0, 53}
		header := append([]byte{byte(3 + len(destination))}, destination...)
		datagram := binary.BigEndian.AppendUint16(nil, uint16(len(wire)))
		datagram = append(datagram, header...)
		if err := writeAll(dnsConn, append(datagram, wire...)); err != nil {
			t.Fatal(err)
		}
		prefix := readBytes(t, dnsConn, 2+len(header))
		if !bytes.Equal(prefix[2:], header) {
			t.Fatalf("invalid hev DNS reply header: %x", prefix)
		}
		checkDNSReply(t, readBytes(t, dnsConn, int(binary.BigEndian.Uint16(prefix))), query.ID, resolver.answerIP)

		// Android retries truncated UDP DNS responses over TCP to the same virtual address.
		tcp := socksRequest(t, proxy, append([]byte{5, socksConnect, 0}, destination...), 0)
		if err := writeFrame16(tcp, wire); err != nil {
			t.Fatal(err)
		}
		reply, err := readFrame16(tcp)
		tcp.Close()
		if err != nil {
			t.Fatal(err)
		}
		checkDNSReply(t, reply, query.ID, resolver.answerIP)
	}
	pool.remove(third)
	socksRequest(t, proxy, request, 4).Close()
}

func checkDNSReply(t *testing.T, reply []byte, id uint16, answerIP byte) {
	t.Helper()
	answer, err := dns.MessageFromWireFormat(reply)
	if err != nil || answer.ID != id || len(answer.Answer) != 1 || !bytes.Equal(answer.Answer[0].Data, []byte{192, 0, 2, answerIP}) {
		t.Fatalf("unexpected DNS answer: %x, %v", reply, err)
	}
}

func checkSSHTransport(t *testing.T, client *ssh.Client, cipher, compression string) {
	t.Helper()
	algorithms := client.Conn.(ssh.AlgorithmsConnMetadata).Algorithms()
	for _, direction := range []ssh.DirectionAlgorithms{algorithms.Read, algorithms.Write} {
		if (cipher != "" && direction.Cipher != cipher) || direction.CompressionName() != compression {
			t.Fatalf("negotiated %s / %s, want %s / %s", direction.Cipher, direction.CompressionName(), cipher, compression)
		}
	}
}

func TestCancelDuringHandshake(t *testing.T) {
	listener, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	client, err := net.DialUDP("udp4", nil, listener.LocalAddr().(*net.UDPAddr))
	if err != nil {
		t.Fatal(err)
	}
	private, err := noise.GeneratePrivkey()
	if err != nil {
		t.Fatal(err)
	}
	var pool clonePool
	id := pool.add(1)
	defer pool.remove(id)
	config := cloneConfig{Host: testHost, DNSTTKey: noise.EncodeKey(noise.PubkeyFromPrivkey(private))}
	done := make(chan string, 1)
	go func() { done <- pool.connect(id, client, config, dnsUpstreams{testDNS1}) }()
	listener.SetReadDeadline(time.Now().Add(5 * time.Second))
	if _, _, err := listener.ReadFromUDP(make([]byte, 4096)); err != nil {
		t.Fatal(err)
	}
	pool.remove(id)
	select {
	case result := <-done:
		if result == "ok" || pool.stats(id) != nil {
			t.Fatal("a canceled clone became eligible")
		}
	case <-time.After(5 * time.Second):
		t.Fatal("removing a clone did not cancel its handshake")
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

func startTestDNSTT(t *testing.T, executable, sshEndpoint string) (*net.UDPAddr, string) {
	t.Helper()
	reserved, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	endpoint := reserved.LocalAddr().(*net.UDPAddr)
	reserved.Close()
	private, err := noise.GeneratePrivkey()
	if err != nil {
		t.Fatal(err)
	}
	server := exec.Command(executable, "-udp", endpoint.String(), "-privkey", noise.EncodeKey(private), testHost, sshEndpoint)
	stderr, err := server.StderrPipe()
	if err != nil {
		t.Fatal(err)
	}
	if err := server.Start(); err != nil {
		t.Fatal(err)
	}
	logFinished := make(chan struct{})
	t.Cleanup(func() {
		server.Process.Kill()
		<-logFinished
		server.Wait()
	})
	ready := make(chan error, 1)
	go func() {
		defer close(logFinished)
		logs := bufio.NewScanner(stderr)
		started := false
		last := ""
		for logs.Scan() {
			last = logs.Text()
			if !started && strings.Contains(last, "effective MTU") {
				ready <- nil
				started = true
			}
		}
		if !started {
			ready <- errors.New("DNSTT server exited during startup: " + last)
		}
	}()
	select {
	case err := <-ready:
		if err != nil {
			t.Fatal(err)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("DNSTT server did not start")
	}
	return endpoint, noise.EncodeKey(noise.PubkeyFromPrivkey(private))
}

func startTestSSH(t *testing.T, compression bool) (string, string, *atomic.Int32) {
	t.Helper()
	_, private, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	signer, err := ssh.NewSignerFromKey(private)
	if err != nil {
		t.Fatal(err)
	}
	var logins atomic.Int32
	config := &ssh.ServerConfig{
		Config: ssh.Config{
			Ciphers:        []string{ssh.CipherAES256GCM, ssh.CipherChaCha20Poly1305},
			Compression:    compression,
			RekeyThreshold: 4096,
		},
		PasswordCallback: func(user ssh.ConnMetadata, password []byte) (*ssh.Permissions, error) {
			logins.Add(1)
			if user.User() == testUser && string(password) == testPass {
				return nil, nil
			}
			return nil, errors.New("invalid test credentials")
		},
	}
	config.AddHostKey(signer)
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { listener.Close() })
	var denied atomic.Bool
	go func() {
		for {
			client, err := listener.Accept()
			if err != nil {
				return
			}
			go serveTestSSH(client, config, &denied)
		}
	}()
	return listener.Addr().String(), ssh.FingerprintSHA256(signer.PublicKey()), &logins
}

func serveTestSSH(client net.Conn, config *ssh.ServerConfig, denied *atomic.Bool) {
	defer client.Close()
	conn, channels, requests, err := ssh.NewServerConn(client, config)
	if err != nil {
		return
	}
	defer conn.Close()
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
		case testDNS1:
			dnsAnswerIP = 1
		case testDNS2:
			dnsAnswerIP = 2
		}
		isEcho := dest.Port == 443 && (dest.Host == "echo.example" || (dest.Host == "failover.example" && denied.Swap(true)))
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
					serveTestDNS(channel, dnsAnswerIP)
				} else if data, err := io.ReadAll(channel); err == nil {
					writeAll(channel, data)
				}
			}()
		}
	}
}

func serveTestDNS(channel ssh.Channel, answerIP byte) {
	query, err := readFrame16(channel)
	if err != nil {
		return
	}
	msg, err := dns.MessageFromWireFormat(query)
	if err != nil || len(msg.Question) != 1 {
		return
	}
	msg.Flags |= 0x8080
	msg.Answer = []dns.RR{{Name: msg.Question[0].Name, Type: 1, Class: dns.ClassIN, TTL: 60, Data: []byte{192, 0, 2, answerIP}}}
	if wire, err := msg.WireFormat(); err == nil {
		writeFrame16(channel, wire)
	}
}

func socksRequest(t *testing.T, server *proxyServer, request []byte, status byte) *net.TCPConn {
	t.Helper()
	conn, err := net.DialTCP("tcp4", nil, server.listener.Addr().(*net.TCPAddr))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { conn.Close() })
	conn.SetDeadline(time.Now().Add(40 * time.Second))
	for _, part := range [][]byte{{5}, {1, 2}} {
		if err := writeAll(conn, part); err != nil {
			t.Fatal(err)
		}
	}
	if reply := readBytes(t, conn, 2); !bytes.Equal(reply, []byte{5, 2}) {
		t.Fatalf("unexpected SOCKS5 authentication method: %x", reply)
	}
	auth := append([]byte{1, byte(len(proxyUser))}, proxyUser...)
	auth = append(auth, byte(len(server.password)))
	auth = append(auth, server.password...)
	if err := writeAll(conn, auth); err != nil {
		t.Fatal(err)
	}
	if reply := readBytes(t, conn, 2); !bytes.Equal(reply, []byte{1, 0}) {
		t.Fatalf("SOCKS5 authentication failed: %x", reply)
	}
	if err := writeAll(conn, request); err != nil {
		t.Fatal(err)
	}
	if reply := readBytes(t, conn, 10); !bytes.Equal(reply[:3], []byte{5, status, 0}) {
		t.Fatalf("SOCKS5 reply to command %d was %x, want status %d", request[1], reply, status)
	}
	return conn
}

func checkEcho(t *testing.T, conn *net.TCPConn, message []byte) {
	t.Helper()
	defer conn.Close()
	if err := writeAll(conn, message); err != nil {
		t.Fatal(err)
	}
	if err := conn.CloseWrite(); err != nil {
		t.Fatal(err)
	}
	if response, err := io.ReadAll(conn); err != nil || !bytes.Equal(response, message) {
		t.Fatalf("echo after half-close = %q, %v; want %q", response, err, message)
	}
}

func readBytes(t *testing.T, source io.Reader, size int) []byte {
	t.Helper()
	buf := make([]byte, size)
	if _, err := io.ReadFull(source, buf); err != nil {
		t.Fatal(err)
	}
	return buf
}
