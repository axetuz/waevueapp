package main

import (
	"bufio"
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"io"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"sync/atomic"

	"github.com/xtls/xray-core/common/geodata"
	"github.com/xtls/xray-core/common/platform"
	"github.com/xtls/xray-core/common/platform/filesystem"
	"google.golang.org/protobuf/encoding/protowire"
)

// Xray collects the garbage twice for every category it loads. With hundreds of lists that takes most of
// the time of a connection: 14 s of 15 in an emulator. Lists of one action mean the same as one list, so
// long rows of them are joined: Xray is given a geo file that begins with the joined categories. Nothing
// is copied, they are read from their places in the real file, which follows them.
var packFrom = 4 // lists of one kind and one action

// How much of geoip.dat one joined list may take, about 16 bytes a network: Xray decodes it at once.
func packLimit() int64 {
	if runtime.GOOS == "ios" {
		return 400 << 10 // as the parts of cmd/geosplit
	}
	return 1 << 20
}

type section struct{ from, size int64 }

// pack is a joined category: its header and the places of its networks or domains.
type pack struct {
	head []byte
	body []section
}

// packs holds the joined categories by the name of the geo file while a core is being built.
var packs atomic.Pointer[map[string][]pack]

func init() {
	open := filesystem.NewFileReader
	filesystem.NewFileReader = func(path string) (io.ReadCloser, error) {
		all := packs.Load()
		if all == nil || len((*all)[filepath.Base(path)]) == 0 {
			return open(path)
		}
		file, err := os.Open(path)
		if err != nil {
			return nil, err
		}
		var parts []io.Reader
		for _, p := range (*all)[filepath.Base(path)] {
			parts = append(parts, bytes.NewReader(p.head))
			for _, s := range p.body {
				parts = append(parts, io.NewSectionReader(file, s.from, s.size))
			}
		}
		return struct {
			io.Reader
			io.Closer
		}{io.MultiReader(append(parts, file)...), file}, nil
	}
}

// packer joins the lists of the rules that are being written.
type packer struct {
	made   map[string][]pack
	places map[string]map[string]section
}

func newPacker() *packer {
	return &packer{map[string][]pack{}, map[string]map[string]section{}}
}

// done makes the joined lists readable for Xray. RunCore takes them away when the core is built.
func (p *packer) done() {
	if len(p.made) > 0 {
		packs.Store(&p.made)
	}
}

// join returns the rules with rows of plain categories replaced. A category that is not in the file stays:
// Xray then refuses the profile, as it should.
func (p *packer) join(kind string, rules []string) (rest []string, joined []string) {
	prefix, file := "geo"+kind+":", geodata.DefaultGeoIPDat
	limit := packLimit()
	if kind == "site" {
		file, limit = geodata.DefaultGeoSiteDat, 1<<62 // decoded domain by domain
	}
	var codes []string
	seen := map[string]bool{}
	for _, rule := range rules {
		code, ok := strings.CutPrefix(rule, prefix)
		// "!" turns a country round, but is a letter in the names of site lists.
		if !ok || strings.Contains(code, "@") || kind == "ip" && strings.Contains(code, "!") {
			rest = append(rest, rule)
		} else if !seen[code] {
			seen[code] = true
			codes = append(codes, code)
		}
	}
	places := p.places[file]
	if len(codes) >= packFrom && places == nil {
		places, _ = locate(filepath.Join(os.Getenv(platform.AssetLocation), file))
		p.places[file] = places
	}
	var row []string
	var size int64
	flush := func() {
		switch len(row) {
		case 0:
		case 1:
			joined = append(joined, prefix+row[0])
		default:
			joined = append(joined, prefix+p.add(file, row, size))
		}
		row, size = nil, 0
	}
	for _, code := range codes {
		place, ok := places[code]
		if !ok || len(codes) < packFrom || place.size > limit {
			joined = append(joined, prefix+code)
			continue
		}
		if size+place.size > limit {
			flush()
		}
		row, size = append(row, code), size+place.size
	}
	flush()
	return
}

// add makes one category. Xray keeps matchers by their names, so the name follows from the content.
func (p *packer) add(file string, codes []string, size int64) string {
	sum := sha256.Sum256([]byte(file + ":" + strings.Join(codes, ",")))
	name := "waevue-" + hex.EncodeToString(sum[:12])
	for _, known := range p.made[file] {
		if bytes.Contains(known.head, []byte(strings.ToUpper(name))) {
			return name
		}
	}
	code := protowire.AppendTag(nil, 1, protowire.BytesType)
	code = protowire.AppendString(code, strings.ToUpper(name))
	head := protowire.AppendTag(nil, 1, protowire.BytesType)
	head = protowire.AppendVarint(head, uint64(len(code))+uint64(size))
	made := pack{head: append(head, code...)}
	for _, c := range codes {
		made.body = append(made.body, p.places[file][c])
	}
	p.made[file] = append(p.made[file], made)
	return name
}

// locate finds the networks or domains of every category: all that follows its code.
func locate(path string) (map[string]section, error) {
	file, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer file.Close()
	r := &fieldReader{Reader: bufio.NewReaderSize(file, 64*1024)}
	places := map[string]section{}
	for {
		num, size, err := r.next()
		if err == io.EOF {
			return places, nil
		}
		if err != nil {
			return nil, err
		}
		end := r.read + size
		if num == 1 {
			num, n, err := r.next()
			if err != nil {
				return nil, err
			}
			if num == 1 && r.read+n <= end {
				code, err := r.body(n)
				if err != nil {
					return nil, err
				}
				places[strings.ToLower(string(code))] = section{int64(r.read), int64(end - r.read)}
			}
		}
		if err := r.skip(end - r.read); err != nil {
			return nil, err
		}
	}
}
