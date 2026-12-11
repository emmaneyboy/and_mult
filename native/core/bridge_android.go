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
)

var androidClones clonePool

var androidProxy struct {
	sync.Mutex
	server *proxyServer
}

//export GoStartProxy
func GoStartProxy(dns1, dns2 *C.char) *C.char {
	androidProxy.Lock()
	defer androidProxy.Unlock()
	if androidProxy.server != nil {
		return nil
	}
	server, err := startProxy(loopbackProxy, &androidClones, dnsUpstreams{C.GoString(dns1), C.GoString(dns2)})
	if err != nil {
		return nil
	}
	androidProxy.server = server
	return C.CString(server.password)
}

//export GoProxyRunning
func GoProxyRunning() C.int {
	androidProxy.Lock()
	defer androidProxy.Unlock()
	if server := androidProxy.server; server != nil && server.ctx.Err() == nil {
		return 1
	}
	return 0
}

//export GoStopProxy
func GoStopProxy() {
	androidProxy.Lock()
	defer androidProxy.Unlock()
	if androidProxy.server != nil {
		androidProxy.server.close()
		androidProxy.server = nil
	}
}

//export GoAddClone
func GoAddClone(weight C.int) C.int64_t {
	return C.int64_t(androidClones.add(int(weight)))
}

//export GoRemoveClone
func GoRemoveClone(handle C.int64_t) {
	androidClones.remove(int64(handle))
}

//export GoSetWeight
func GoSetWeight(handle C.int64_t, weight C.int) {
	androidClones.setWeight(int64(handle), int(weight))
}

//export GoSetLoadBalancing
func GoSetLoadBalancing(mode C.int) {
	androidClones.setMode(balanceMode(mode))
}

//export GoCloneStats
func GoCloneStats(handle C.int64_t, result *C.int64_t) C.int {
	values := androidClones.stats(int64(handle))
	if values == nil {
		return 0
	}
	output := unsafe.Slice(result, len(values))
	for i, value := range values {
		output[i] = C.int64_t(value)
	}
	return 1
}

//export GoConnectClone
func GoConnectClone(handle C.int64_t, fd C.int, config *C.char, length C.int) *C.char {
	// FileConn duplicates the socket. Close the JNI descriptor immediately.
	file := os.NewFile(uintptr(fd), "protected-udp")
	conn, err := net.FileConn(file)
	file.Close()
	if err != nil {
		return C.CString("resolver")
	}
	udp, ok := conn.(*net.UDPConn)
	if !ok {
		conn.Close()
		return C.CString("resolver")
	}
	var cfg cloneConfig
	// The C buffer remains valid for this call. Unmarshal owns its string copies.
	if err := json.Unmarshal(unsafe.Slice((*byte)(unsafe.Pointer(config)), int(length)), &cfg); err != nil {
		udp.Close()
		return C.CString("config")
	}
	androidProxy.Lock()
	server := androidProxy.server
	androidProxy.Unlock()
	if server == nil {
		udp.Close()
		return C.CString("stopped")
	}
	return C.CString(server.pool.connect(int64(handle), udp, cfg, server.dns))
}
