package main

import (
	"bytes"
	"testing"
)

func TestProxyLogHidesAddresses(t *testing.T) {
	var out bytes.Buffer
	f := &addressFilter{out: &out}
	for _, part := range []string{"[/203.0.1", "13.77:51234|Steve] -> connected\nBinding to /0.0.0.0:19132\n", "hub 127.0.0.1:19134 version 1.26.50\n", "[2001:db8::7]:5000 fe80::1c2d:3e4f candidate 2001:db8:1:2:3:4:5:6 at 02:51:39 rtc::impl::Ice [::1]:80 last 198.51.100.7"} {
		if n, err := f.Write([]byte(part)); err != nil || n != len(part) {
			t.Fatal(n, err)
		}
	}
	if err := f.flush(len(f.rest)); err != nil {
		t.Fatal(err)
	}
	if want := "[/[hidden]:51234|Steve] -> connected\nBinding to /0.0.0.0:19132\nhub 127.0.0.1:19134 version 1.26.50\n[[hidden]]:5000 [hidden] candidate [hidden] at 02:51:39 rtc::impl::Ice [::1]:80 last [hidden]"; out.String() != want {
		t.Fatal(out.String())
	}
}
