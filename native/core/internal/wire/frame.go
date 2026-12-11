package wire

import (
	"encoding/binary"
	"errors"
	"io"
	"math"
)

func WriteFrame16(w io.Writer, data []byte) error {
	if len(data) > math.MaxUint16 {
		return errors.New("frame too large")
	}
	frame := binary.BigEndian.AppendUint16(make([]byte, 0, 2+len(data)), uint16(len(data)))
	frame = append(frame, data...)
	return WriteAll(w, frame)
}

func ReadFrame16(r io.Reader) ([]byte, error) {
	var header [2]byte
	if _, err := io.ReadFull(r, header[:]); err != nil {
		return nil, err
	}
	data := make([]byte, binary.BigEndian.Uint16(header[:]))
	_, err := io.ReadFull(r, data)
	return data, err
}

func WriteAll(w io.Writer, data []byte) error {
	n, err := w.Write(data)
	if err == nil && n != len(data) {
		return io.ErrShortWrite
	}
	return err
}
