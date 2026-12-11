package ssh

/*
#cgo LDFLAGS: -lz
#include <stdlib.h>
#include <zlib.h>

static z_stream *ssh_zlib_new(int encode) {
    z_stream *stream = calloc(1, sizeof(*stream));
    if (!stream)
        return NULL;
    // Use Huffman coding without shared dictionary back-references on send.
    int status = encode
        ? deflateInit2(stream, Z_BEST_SPEED, Z_DEFLATED, 15, 8, Z_HUFFMAN_ONLY)
        : inflateInit(stream);
    if (status != Z_OK) {
        free(stream);
        return NULL;
    }
    return stream;
}

static int ssh_zlib_packet(z_stream *stream, int encode,
                           unsigned char *input, unsigned int size,
                           unsigned char *output, unsigned int limit) {
    stream->next_in = input;
    stream->avail_in = size;
    stream->next_out = output;
    stream->avail_out = limit;
    int status = encode ? deflate(stream, Z_PARTIAL_FLUSH) : inflate(stream, Z_SYNC_FLUSH);
    // Never retain pointers to the Go input or output buffer.
    stream->next_in = Z_NULL;
    stream->next_out = Z_NULL;
    if (status != Z_OK || stream->avail_in != 0 || stream->avail_out == 0)
        return -1;
    return (int)(limit - stream->avail_out);
}

static void ssh_zlib_free(z_stream *stream, int encode) {
    if (encode)
        deflateEnd(stream);
    else
        inflateEnd(stream);
    free(stream);
}
*/
import "C"

import (
	"errors"
	"io"
	"sync"
	"sync/atomic"
)

const (
	zlibDecode = 0
	zlibEncode = 1
)

// The compressed payload is encrypted on write and authenticated before decompression on read.
type compressedPacketCipher struct {
	packetCipher
	stream        *packetZlib
	authenticated *atomic.Bool
}

func (s *connectionState) withCompression(cipher packetCipher, algorithm string, authenticated *atomic.Bool) packetCipher {
	if algorithm != compressionDelayedZlib {
		return cipher
	}
	return &compressedPacketCipher{packetCipher: cipher, stream: &s.compression, authenticated: authenticated}
}

func (c *compressedPacketCipher) readCipherPacket(seqNum uint32, r io.Reader) ([]byte, error) {
	packet, err := c.packetCipher.readCipherPacket(seqNum, r)
	if err != nil || len(packet) == 0 || !c.authenticated.Load() {
		return packet, err
	}
	return c.stream.process(packet, zlibDecode)
}

func (c *compressedPacketCipher) writeCipherPacket(seqNum uint32, w io.Writer, rand io.Reader, packet []byte) error {
	if c.authenticated.Load() {
		encoded, err := c.stream.process(packet, zlibEncode)
		if err != nil {
			return err
		}
		packet = encoded
	}
	return c.packetCipher.writeCipherPacket(seqNum, w, rand, packet)
}

// One stream per direction, with a bounded buffer and a lock for transport shutdown.
type packetZlib struct {
	mu     sync.Mutex
	stream *C.z_stream
	buffer []byte
	encode C.int
	closed bool
}

func (z *packetZlib) process(packet []byte, encode C.int) ([]byte, error) {
	z.mu.Lock()
	defer z.mu.Unlock()
	if z.closed {
		return nil, io.ErrClosedPipe
	}
	if len(packet) == 0 || len(packet) >= maxPacket {
		return nil, errors.New("ssh: invalid payload size for compression")
	}
	if z.stream == nil {
		z.stream = C.ssh_zlib_new(encode)
		if z.stream == nil {
			return nil, errors.New("ssh: could not initialize compression")
		}
		z.encode = encode
	}
	if z.buffer == nil {
		z.buffer = make([]byte, maxPacket)
	}
	n := C.ssh_zlib_packet(z.stream, encode, (*C.uchar)(&packet[0]), C.uint(len(packet)),
		(*C.uchar)(&z.buffer[0]), C.uint(len(z.buffer)))
	if n <= 0 {
		return nil, errors.New("ssh: invalid or oversized compressed packet")
	}
	return z.buffer[:int(n)], nil
}

func (z *packetZlib) reset() {
	z.mu.Lock()
	defer z.mu.Unlock()
	z.freeStream()
}

func (z *packetZlib) close() {
	z.mu.Lock()
	defer z.mu.Unlock()
	z.closed = true
	z.freeStream()
	z.buffer = nil
}

func (z *packetZlib) freeStream() {
	if z.stream != nil {
		C.ssh_zlib_free(z.stream, z.encode)
		z.stream = nil
	}
}
