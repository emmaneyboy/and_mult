package wire

import (
	"bytes"
	"errors"
	"io"
	"testing"
)

func TestFrameRoundTripAndBounds(t *testing.T) {
	var encoded bytes.Buffer
	payload := []byte("DNS payload")
	if err := WriteFrame16(&encoded, payload); err != nil {
		t.Fatal(err)
	}
	if got, err := ReadFrame16(&encoded); err != nil || !bytes.Equal(got, payload) {
		t.Fatalf("round trip: %v, %v", got, err)
	}
	if err := WriteFrame16(&encoded, make([]byte, 1<<16)); err == nil || encoded.Len() != 0 {
		t.Fatal("oversized frame should fail before writing")
	}
	if _, err := ReadFrame16(bytes.NewReader([]byte{0, 3, 1})); !errors.Is(err, io.ErrUnexpectedEOF) {
		t.Fatalf("truncated frame: %v", err)
	}
}
