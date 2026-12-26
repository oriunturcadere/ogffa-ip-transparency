package main

import (
	"bytes"
	"io"
	"net/netip"
	"regexp"
	"unicode"
)

var (
	ipv4 = regexp.MustCompile(`\d{1,3}(?:\.\d{1,3}){3}`)
	ipv6 = regexp.MustCompile(`[0-9a-fA-F]{0,4}(?::[0-9a-fA-F]{0,4}){2,7}`)
)

// addressFilter keeps player addresses out of proxy/console.log, which is the
// proxy's only log. Local addresses stay, because they belong to the servers.
type addressFilter struct {
	out  io.Writer
	rest []byte
}

func (f *addressFilter) Write(b []byte) (int, error) {
	f.rest = append(f.rest, b...)
	end := bytes.LastIndexByte(f.rest, '\n') + 1
	if end == 0 && len(f.rest) < 1<<20 {
		return len(b), nil // an address may still be cut in two
	}
	if end == 0 {
		end = len(f.rest)
	}
	err := f.flush(end)
	return len(b), err
}

func (f *addressFilter) flush(end int) error {
	line := ipv4.ReplaceAllFunc(f.rest[:end], func(ip []byte) []byte {
		if bytes.HasPrefix(ip, []byte("127.")) || string(ip) == "0.0.0.0" {
			return ip
		}
		return []byte("[hidden]")
	})
	// NetherNet also knows the IPv6 addresses of players. A time has colons too.
	word := func(i int) bool {
		return i >= 0 && i < len(line) && (unicode.IsLetter(rune(line[i])) || unicode.IsDigit(rune(line[i])) || line[i] == '_')
	}
	var hidden []byte
	from := 0
	for _, at := range ipv6.FindAllIndex(line, -1) {
		a, err := netip.ParseAddr(string(line[at[0]:at[1]]))
		if err != nil || a.IsLoopback() || a.IsUnspecified() || word(at[0]-1) || word(at[1]) { // part of a name such as abc::def
			continue
		}
		hidden = append(append(hidden, line[from:at[0]]...), "[hidden]"...)
		from = at[1]
	}
	line = append(hidden, line[from:]...)
	_, err := f.out.Write(line)
	f.rest = append(f.rest[:0], f.rest[end:]...)
	return err
}

// Waterdog's own settings also write every address to proxy/logs. This replaces them.
const proxyLogging = `<?xml version="1.0" encoding="UTF-8"?>
<!-- Written on every start. There is no log file here on purpose: the server filters
     player addresses out of this output and saves it as console.log. -->
<Configuration status="WARN" shutdownHook="disable">
    <Appenders>
        <Console name="Console"><PatternLayout pattern="%d{yyyy-MM-dd HH:mm:ss} [%level] %msg%n"/></Console>
        <!-- Waterdog looks these two up by name. -->
        <Console name="Console-Plugin"><PatternLayout pattern="%d{yyyy-MM-dd HH:mm:ss} [%level] [%c{1}] %msg%n"/></Console>
        <Null name="File-Plugin"/>
    </Appenders>
    <Loggers><Root level="info"><AppenderRef ref="Console"/></Root></Loggers>
</Configuration>
`
