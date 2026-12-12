package proxy

import (
	"encoding/binary"
	"testing"

	"www.bamsoftware.com/git/dnstt.git/dns"
)

func TestDNSUpstreamCandidates(t *testing.T) {
	primary := "192.0.2.53:53"
	secondary := "192.0.2.54:53"
	tests := []struct {
		host      string
		upstreams DNSUpstreams
		want      []string
	}{
		{host: virtualDNS1, upstreams: DNSUpstreams{primary, secondary}, want: []string{primary, secondary}},
		{host: virtualDNS2, upstreams: DNSUpstreams{primary, secondary}, want: []string{secondary, primary}},
		{host: "8.8.8.8", upstreams: DNSUpstreams{primary, secondary}, want: []string{primary, secondary}},
		{host: virtualDNS2, upstreams: DNSUpstreams{primary, ""}, want: []string{primary}},
	}
	for _, test := range tests {
		got := test.upstreams.candidates(test.host)
		if len(got) != len(test.want) {
			t.Fatalf("candidate count for %q = %v, want %v", test.host, got, test.want)
		}
		for index := range got {
			if got[index] != test.want[index] {
				t.Fatalf("candidates for %q = %v, want %v", test.host, got, test.want)
			}
		}
	}
	if got := (DNSUpstreams{primary, primary}).candidates(virtualDNS1); len(got) != 1 {
		t.Fatalf("duplicate upstreams were not removed: %v", got)
	}
}

func TestDNSResponseFallbackCodes(t *testing.T) {
	for _, test := range []struct {
		rcode byte
		want  bool
	}{{rcode: 2, want: true}, {rcode: 5, want: true}, {rcode: 3, want: false}, {rcode: 0, want: false}} {
		answer := make([]byte, 12)
		answer[3] = test.rcode
		if got := dnsResponseNeedsFallback(answer); got != test.want {
			t.Errorf("fallback for RCODE %d = %t, want %t", test.rcode, got, test.want)
		}
	}
}

func TestFitDNSAnswerMarksOversizedUDPResponseTruncated(t *testing.T) {
	name, _ := dns.ParseName("example.com")
	query := dns.Message{ID: 42, Flags: 0x0100,
		Question: []dns.Question{{Name: name, Type: 1, Class: dns.ClassIN}}}
	answer := make([]byte, 600)
	binary.BigEndian.PutUint16(answer, query.ID)
	binary.BigEndian.PutUint16(answer[2:], 0x8180)

	reply, err := dns.MessageFromWireFormat(fitDNSAnswer(query, answer))
	if err != nil || reply.ID != query.ID || reply.Flags&0x0200 == 0 {
		t.Fatalf("oversized UDP answer did not request TCP retry: %#v, %v", reply, err)
	}
}
