package main

import (
	"bufio"
	"io"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"

	"google.golang.org/protobuf/encoding/protowire"
)

// geoIndex lists the categories of geoip.dat and geosite.dat for the hints of the routing page, one per
// line: "ip" or "site", the code, the number of its entries and the attributes of its domains.
//
//	ip	ru	12345
//	site	google	1068	ads,cn
//
// The files are read as a stream: together they are 25 MB, and a phone needs only the names.
func geoIndex(dir string) (string, error) {
	var out strings.Builder
	for _, kind := range []string{"ip", "site"} {
		list, err := indexFile(filepath.Join(dir, "geo"+kind+".dat"), kind)
		if err != nil {
			return "", err
		}
		for _, c := range list {
			out.WriteString(kind + "\t" + c.code + "\t" + strconv.Itoa(c.count))
			if len(c.attrs) > 0 {
				slices.Sort(c.attrs)
				out.WriteString("\t" + strings.Join(c.attrs, ","))
			}
			out.WriteByte('\n')
		}
	}
	return out.String(), nil
}

type category struct {
	code  string
	count int
	attrs []string
}

func indexFile(path, kind string) (list []category, err error) {
	file, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer file.Close()
	r := &fieldReader{Reader: bufio.NewReaderSize(file, 64*1024)}
	for {
		num, size, err := r.next()
		if err == io.EOF {
			return list, nil
		}
		if err != nil {
			return nil, err
		}
		if num != 1 {
			if err := r.skip(size); err != nil {
				return nil, err
			}
			continue
		}
		c, err := indexEntry(r, size, kind)
		if err != nil {
			return nil, err
		}
		// "us~2" is a part of "us", see cmd/geosplit.
		code, _, part := strings.Cut(c.code, "~")
		if last := len(list) - 1; part && last >= 0 && list[last].code == code {
			list[last].count += c.count
			continue
		}
		c.code = code
		if code != "" && !strings.ContainsAny(code, "\t\n") {
			list = append(list, c)
		}
	}
}

// An entry is a code (field 1) and its networks or domains (field 2).
func indexEntry(r *fieldReader, size int, kind string) (c category, err error) {
	end := r.read + size
	for r.read < end {
		num, n, err := r.next()
		if err != nil {
			return c, unexpected(err)
		}
		if num == 2 {
			c.count++
		}
		if num == 1 || num == 2 && kind == "site" {
			body, err := r.body(n)
			if err != nil {
				return c, unexpected(err)
			}
			if num == 1 {
				c.code = strings.ToLower(string(body))
			} else {
				c.attrs = domainAttributes(body, c.attrs)
			}
		} else if err := r.skip(n); err != nil {
			return c, unexpected(err)
		}
	}
	return c, nil
}

// domainAttributes adds the attribute keys of an encoded Domain that are not in the list yet.
func domainAttributes(b []byte, known []string) []string {
	fields(b, func(num protowire.Number, attribute []byte) {
		if num != 3 {
			return
		}
		fields(attribute, func(num protowire.Number, key []byte) {
			if num == 1 && !slices.Contains(known, string(key)) {
				known = append(known, string(key))
			}
		})
	})
	return known
}

// fields calls fn for every length-delimited field of an encoded message.
func fields(b []byte, fn func(protowire.Number, []byte)) {
	for len(b) > 0 {
		num, typ, n := protowire.ConsumeTag(b)
		if n < 0 {
			return
		}
		b = b[n:]
		if typ == protowire.BytesType {
			value, n := protowire.ConsumeBytes(b)
			if n < 0 {
				return
			}
			fn(num, value)
			b = b[n:]
			continue
		}
		if n = protowire.ConsumeFieldValue(num, typ, b); n < 0 {
			return
		}
		b = b[n:]
	}
}

// fieldReader reads protobuf fields from a stream. The geo files hold only length-delimited ones
// down to the level it is used for; varints are read over.
type fieldReader struct {
	*bufio.Reader
	read    int
	scratch []byte
}

func (r *fieldReader) varint() (uint64, error) {
	var x uint64
	for shift := uint(0); shift < 64; shift += 7 {
		b, err := r.ReadByte()
		if err != nil {
			return 0, err
		}
		r.read++
		x |= uint64(b&0x7f) << shift
		if b < 0x80 {
			return x, nil
		}
	}
	return 0, invalid
}

// next returns the number of the next length-delimited field and the length of its body.
func (r *fieldReader) next() (int, int, error) {
	for {
		tag, err := r.varint()
		if err != nil {
			return 0, 0, err
		}
		value, err := r.varint()
		if err != nil {
			return 0, 0, unexpected(err)
		}
		switch tag & 7 {
		case 0:
		case 2:
			if value > 1<<30 {
				return 0, 0, invalid
			}
			return int(tag >> 3), int(value), nil
		default:
			return 0, 0, invalid
		}
	}
}

func (r *fieldReader) skip(n int) error {
	done, err := r.Discard(n)
	r.read += done
	return unexpected(err)
}

// body is valid until the next call.
func (r *fieldReader) body(n int) ([]byte, error) {
	r.scratch = slices.Grow(r.scratch[:0], n)[:n]
	done, err := io.ReadFull(r, r.scratch)
	r.read += done
	return r.scratch, err
}

func unexpected(err error) error {
	if err == io.EOF {
		return io.ErrUnexpectedEOF
	}
	return err
}
