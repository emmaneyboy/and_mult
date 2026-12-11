package main

/*
#include <stdint.h>
*/
import "C"

import (
	"encoding/json"
	"net"
	"os"
	"sync"
	"unsafe"

	"github.com/emmaneyboy/and_mult/native/core/internal/proxy"
	"github.com/emmaneyboy/and_mult/native/core/internal/sshpool"
)

const loopbackProxy = "127.0.0.1:10808"

var androidClones sshpool.Pool

var androidProxy struct {
	sync.Mutex
	server *proxy.Server
	dns    proxy.DNSUpstreams
}

//export GoStartProxy
func GoStartProxy(dns1, dns2 *C.char) *C.char {
	androidProxy.Lock()
	defer androidProxy.Unlock()
	if androidProxy.server != nil {
		return nil
	}
	dns := proxy.DNSUpstreams{C.GoString(dns1), C.GoString(dns2)}
	server, err := proxy.Start(loopbackProxy, &androidClones, dns)
	if err != nil {
		return nil
	}
	androidProxy.server = server
	androidProxy.dns = dns
	return C.CString(server.Password())
}

//export GoProxyRunning
func GoProxyRunning() C.int {
	androidProxy.Lock()
	defer androidProxy.Unlock()
	if server := androidProxy.server; server != nil && server.Running() {
		return 1
	}
	return 0
}

//export GoStopProxy
func GoStopProxy() {
	androidProxy.Lock()
	defer androidProxy.Unlock()
	androidClones.Close()
	if androidProxy.server != nil {
		androidProxy.server.Close()
		androidProxy.server = nil
	}
}

//export GoAddClone
func GoAddClone(weight C.int) C.int64_t {
	return C.int64_t(androidClones.Add(int(weight)))
}

//export GoRemoveClone
func GoRemoveClone(handle C.int64_t) {
	androidClones.Remove(int64(handle))
}

//export GoSetDraining
func GoSetDraining(handle C.int64_t, draining C.int) C.int {
	if androidClones.SetDraining(int64(handle), draining != 0) {
		return 1
	}
	return 0
}

//export GoSetKeepAlivePaused
func GoSetKeepAlivePaused(paused C.int) {
	androidClones.SetKeepAlivePaused(paused != 0)
}

//export GoSetWeight
func GoSetWeight(handle C.int64_t, weight C.int) {
	androidClones.SetWeight(int64(handle), int(weight))
}

//export GoSetLoadBalancing
func GoSetLoadBalancing(mode C.int) {
	androidClones.SetMode(int(mode))
}

//export GoCloneStats
func GoCloneStats(handle C.int64_t, result *C.int64_t) C.int {
	stats := androidClones.Stats(int64(handle))
	if stats == nil {
		return 0
	}
	var drained int64
	if stats.Drained {
		drained = 1
	}
	values := [...]int64{stats.LatencyMs, stats.ActiveConnections, stats.FailurePermille,
		stats.LastKeepAliveMillis, int64(stats.EndReason), drained}
	output := unsafe.Slice(result, len(values))
	for i, value := range values {
		output[i] = C.int64_t(value)
	}
	return 1
}

//export GoConnectClone
func GoConnectClone(handle C.int64_t, fd C.int, buffer *C.char, configSize, keyAuth, credentialSize, passphraseSize C.int) *C.char {
	// FileConn duplicates the socket. Close the JNI descriptor immediately.
	file := os.NewFile(uintptr(fd), "protected-udp")
	conn, err := net.FileConn(file)
	file.Close()
	if err != nil {
		return C.CString("resolver_socket")
	}
	udp, ok := conn.(*net.UDPConn)
	if !ok {
		conn.Close()
		return C.CString("resolver_socket")
	}
	var cfg sshpool.Config
	// JNI owns and wipes this buffer. Only SSH settings are decoded as JSON.
	payload := unsafe.Slice((*byte)(unsafe.Pointer(buffer)), int(configSize)+int(credentialSize)+int(passphraseSize))
	if err := json.Unmarshal(payload[:configSize], &cfg); err != nil {
		udp.Close()
		return C.CString("native")
	}
	secrets := payload[configSize:]
	if keyAuth != 0 {
		cfg.PrivateKey = secrets[:credentialSize]
		cfg.Passphrase = secrets[credentialSize:]
	} else {
		cfg.Password = secrets[:credentialSize]
	}
	androidProxy.Lock()
	running := androidProxy.server != nil && androidProxy.server.Running()
	dns := androidProxy.dns
	androidProxy.Unlock()
	if !running {
		udp.Close()
		return C.CString("stopped")
	}
	return C.CString(androidClones.Connect(int64(handle), udp, cfg, dns))
}
