package proxy

import (
	"bufio"
	"bytes"
	"crypto/ed25519"
	"crypto/rand"
	"encoding/binary"
	"encoding/pem"
	"errors"
	"io"
	"net"
	"os"
	"os/exec"
	"strings"
	"testing"
	"time"

	"github.com/emmaneyboy/and_mult/native/core/internal/sshpool"
	"github.com/emmaneyboy/and_mult/native/core/internal/testssh"
	"github.com/emmaneyboy/and_mult/native/core/internal/wire"
	"golang.org/x/crypto/ssh"
	"www.bamsoftware.com/git/dnstt.git/dns"
	"www.bamsoftware.com/git/dnstt.git/noise"
)

const testHost = "t.example"

func TestDNSTTToSOCKS(t *testing.T) {
	binaryPath := os.Getenv("DNSTT_SERVER")
	if binaryPath == "" {
		t.Skip("DNSTT_SERVER is set by Android CI")
	}
	publicKey, privateKey, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	authorizedKey, err := ssh.NewPublicKey(publicKey)
	if err != nil {
		t.Fatal(err)
	}
	passphrase := []byte("encrypted-test-key")
	keyBlock, err := ssh.MarshalPrivateKeyWithPassphrase(privateKey, "test user", passphrase)
	if err != nil {
		t.Fatal(err)
	}
	server := testssh.Start(t, true, authorizedKey)
	resolver, key := startTestDNSTT(t, binaryPath, server.Address)
	var pool sshpool.Pool
	dnsServers := DNSUpstreams{testssh.DNS1, testssh.DNS2}
	config := sshpool.Config{Host: testHost, DNSTTKey: key, Username: testssh.User, Password: []byte(testssh.Password)}
	start := func(config sshpool.Config, expected string) int64 {
		t.Helper()
		config.Password = bytes.Clone(config.Password)
		config.PrivateKey = bytes.Clone(config.PrivateKey)
		config.Passphrase = bytes.Clone(config.Passphrase)
		id := pool.Add(1)
		t.Cleanup(func() { pool.Remove(id) })
		udp, err := net.DialUDP("udp4", nil, resolver)
		if err != nil {
			t.Fatal(err)
		}
		if status := pool.Connect(id, udp, config, dnsServers); status != expected {
			t.Fatalf("connect status = %q, want %q", status, expected)
		}
		return id
	}
	start(config, "trust:"+server.Fingerprint)
	config.Fingerprint = "SHA256:previous-key"
	start(config, "changed")
	if server.AuthAttempts.Load() != 0 {
		t.Fatal("SSH received a password before host identity was trusted")
	}
	config.Fingerprint = server.Fingerprint
	wrongLogin := config
	wrongLogin.Password = []byte("wrong")
	start(wrongLogin, "auth")
	unsupportedCipher := config
	unsupportedCipher.Cipher = ssh.CipherAES128CTR
	start(unsupportedCipher, "algorithms")
	first := start(config, "ok")
	testssh.CheckAlgorithms(t, *server.Algorithms.Load(), ssh.CipherAES256GCM, "none")

	proxy, err := Start("127.0.0.1:0", &pool, dnsServers)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(proxy.Close)
	request := append([]byte{5, socksConnect, 0, 3, 12}, []byte("echo.example")...)
	request = binary.BigEndian.AppendUint16(request, 443)
	retained := socksRequest(t, proxy, request, 0)
	pool.SetMode(1) // Weighted least connections, as sent by Android.
	second := start(config, "ok")
	pool.Remove(second)
	if pool.Stats(first) == nil {
		t.Fatal("stopping one clone stopped the other")
	}
	checkEcho(t, retained, []byte("connection survives switching modes and stopping its neighbor"))

	compressed := config
	compressed.Cipher = ssh.CipherChaCha20Poly1305
	compressed.Compression = true
	compressed.Password = nil
	compressed.PrivateKey = pem.EncodeToMemory(keyBlock)
	start(compressed, "key_passphrase_required")
	compressed.Passphrase = passphrase
	untrustedKey := compressed
	untrustedKey.Fingerprint = ""
	authAttempts := server.AuthAttempts.Load()
	start(untrustedKey, "trust:"+server.Fingerprint)
	if server.AuthAttempts.Load() != authAttempts {
		t.Fatal("SSH received a client key before the host identity was trusted")
	}
	third := start(compressed, "ok")
	testssh.CheckAlgorithms(t, *server.Algorithms.Load(), ssh.CipherChaCha20Poly1305, "zlib@openssh.com")
	pool.SetMode(2) // Weighted round robin.
	// Force the SSH server to deny the first channel open for this destination.
	// A successful reply requires the balancer to try the other live clone.
	failover := append([]byte{5, socksConnect, 0, 3, 16}, []byte("failover.example")...)
	failover = binary.BigEndian.AppendUint16(failover, 443)
	checkEcho(t, socksRequest(t, proxy, failover, 0), []byte("retry a new flow"))
	pool.Remove(first)
	if pool.Stats(third) == nil {
		t.Fatal("replacement clone is missing")
	}
	checkEcho(t, socksRequest(t, proxy, request, 0), bytes.Repeat([]byte("compressed traffic on the remaining clone\n"), 128))

	dnsConn := socksRequest(t, proxy, []byte{5, hevForwardUDP, 0, 1, 0, 0, 0, 0, 0, 0}, 0)
	defer dnsConn.Close()
	name, _ := dns.ParseName("example.com")
	query := dns.Message{ID: 42, Flags: 0x0100, Question: []dns.Question{{Name: name, Type: 1, Class: dns.ClassIN}}}
	queryWire, err := query.WireFormat()
	if err != nil {
		t.Fatal(err)
	}
	for _, resolver := range []struct{ virtualIP, answerIP byte }{{2, 1}, {3, 2}} {
		destination := []byte{1, 10, 77, 0, resolver.virtualIP, 0, 53}
		header := append([]byte{byte(3 + len(destination))}, destination...)
		datagram := binary.BigEndian.AppendUint16(nil, uint16(len(queryWire)))
		datagram = append(datagram, header...)
		if err := wire.WriteAll(dnsConn, append(datagram, queryWire...)); err != nil {
			t.Fatal(err)
		}
		prefix := readBytes(t, dnsConn, 2+len(header))
		if !bytes.Equal(prefix[2:], header) {
			t.Fatalf("invalid hev DNS reply header: %x", prefix)
		}
		checkDNSReply(t, readBytes(t, dnsConn, int(binary.BigEndian.Uint16(prefix))), query.ID, resolver.answerIP)

		// Android retries truncated UDP DNS responses over TCP to the same virtual address.
		tcp := socksRequest(t, proxy, append([]byte{5, socksConnect, 0}, destination...), 0)
		if err := wire.WriteFrame16(tcp, queryWire); err != nil {
			t.Fatal(err)
		}
		reply, err := wire.ReadFrame16(tcp)
		tcp.Close()
		if err != nil {
			t.Fatal(err)
		}
		checkDNSReply(t, reply, query.ID, resolver.answerIP)
	}
	checkDNSOverUDP(t, dnsConn, []byte{1, 8, 8, 8, 8, 0, 53}, queryWire, query.ID, 1)

	fallbackProxy, err := Start("127.0.0.1:0", &pool, DNSUpstreams{"192.0.2.99:53", testssh.DNS2})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(fallbackProxy.Close)
	fallbackConn := socksRequest(t, fallbackProxy, []byte{5, hevForwardUDP, 0, 1, 0, 0, 0, 0, 0, 0}, 0)
	defer fallbackConn.Close()
	checkDNSOverUDP(t, fallbackConn, []byte{1, 10, 77, 0, 2, 0, 53}, queryWire, query.ID, 2)

	fallbackTCP := socksRequest(t, fallbackProxy,
		append([]byte{5, socksConnect, 0}, []byte{1, 10, 77, 0, 2, 0, 53}...), 0)
	defer fallbackTCP.Close()
	if err := wire.WriteFrame16(fallbackTCP, queryWire); err != nil {
		t.Fatal(err)
	}
	tcpAnswer, err := wire.ReadFrame16(fallbackTCP)
	if err != nil {
		t.Fatal(err)
	}
	checkDNSReply(t, tcpAnswer, query.ID, 2)
	draining := socksRequest(t, proxy, request, 0)
	if !pool.SetDraining(third, true) {
		t.Fatal("could not drain a running clone")
	}
	if pool.Stats(third).Drained {
		t.Fatal("clone reported drained while an established connection was still open")
	}
	socksRequest(t, proxy, request, 4).Close()
	checkEcho(t, draining, []byte("an existing flow survives draining"))
	if !pool.SetDraining(third, false) {
		t.Fatal("could not cancel the drain")
	}
	checkEcho(t, socksRequest(t, proxy, request, 0), []byte("accepts new connections again"))
	pool.Remove(third)
}

func checkDNSOverUDP(t *testing.T, conn *net.TCPConn, destination, query []byte, id uint16, answerIP byte) {
	t.Helper()
	header := append([]byte{byte(3 + len(destination))}, destination...)
	datagram := binary.BigEndian.AppendUint16(nil, uint16(len(query)))
	datagram = append(datagram, header...)
	if err := wire.WriteAll(conn, append(datagram, query...)); err != nil {
		t.Fatal(err)
	}
	prefix := readBytes(t, conn, 2+len(header))
	if !bytes.Equal(prefix[2:], header) {
		t.Fatalf("invalid hev DNS reply header: %x", prefix)
	}
	checkDNSReply(t, readBytes(t, conn, int(binary.BigEndian.Uint16(prefix))), id, answerIP)
}

func checkDNSReply(t *testing.T, reply []byte, id uint16, answerIP byte) {
	t.Helper()
	answer, err := dns.MessageFromWireFormat(reply)
	if err != nil || answer.ID != id || len(answer.Answer) != 1 || !bytes.Equal(answer.Answer[0].Data, []byte{192, 0, 2, answerIP}) {
		t.Fatalf("unexpected DNS answer: %x, %v", reply, err)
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
	var pool sshpool.Pool
	id := pool.Add(1)
	defer pool.Remove(id)
	config := sshpool.Config{Host: testHost, DNSTTKey: noise.EncodeKey(noise.PubkeyFromPrivkey(private)), Password: []byte(testssh.Password)}
	done := make(chan string, 1)
	go func() { done <- pool.Connect(id, client, config, DNSUpstreams{testssh.DNS1}) }()
	listener.SetReadDeadline(time.Now().Add(5 * time.Second))
	if _, _, err := listener.ReadFromUDP(make([]byte, 4096)); err != nil {
		t.Fatal(err)
	}
	pool.Remove(id)
	select {
	case result := <-done:
		if result != "stopped" || pool.Stats(id) != nil {
			t.Fatalf("canceled clone returned %q or became eligible", result)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("removing a clone did not cancel its handshake")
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

func socksRequest(t *testing.T, server *Server, request []byte, status byte) *net.TCPConn {
	t.Helper()
	conn, err := net.DialTCP("tcp4", nil, server.listener.Addr().(*net.TCPAddr))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { conn.Close() })
	conn.SetDeadline(time.Now().Add(40 * time.Second))
	for _, part := range [][]byte{{5}, {1, 2}} {
		if err := wire.WriteAll(conn, part); err != nil {
			t.Fatal(err)
		}
	}
	if reply := readBytes(t, conn, 2); !bytes.Equal(reply, []byte{5, 2}) {
		t.Fatalf("unexpected SOCKS5 authentication method: %x", reply)
	}
	auth := append([]byte{1, byte(len(proxyUser))}, proxyUser...)
	auth = append(auth, byte(len(server.password)))
	auth = append(auth, server.password...)
	if err := wire.WriteAll(conn, auth); err != nil {
		t.Fatal(err)
	}
	if reply := readBytes(t, conn, 2); !bytes.Equal(reply, []byte{1, 0}) {
		t.Fatalf("SOCKS5 authentication failed: %x", reply)
	}
	if err := wire.WriteAll(conn, request); err != nil {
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
	if err := wire.WriteAll(conn, message); err != nil {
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
