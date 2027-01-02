package kit

import (
	"encoding/binary"
	"errors"
	"net/netip"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
)

// Reads the categories of geosite.dat and geoip.dat (protobuf lists of v2fly/geoip and
// domain-list-community) into sets that take little memory: a domain is a hash of eight bytes, a network a
// pair of addresses.

var errGeo = errors.New("повреждены геобазы")

// fields calls fn for every field of an encoded message, with the bytes or the number in it.
func fields(b []byte, fn func(num int, value []byte, number uint64) bool) error {
	for len(b) > 0 {
		tag, n := binary.Uvarint(b)
		if n <= 0 {
			return errGeo
		}
		b = b[n:]
		value, n := binary.Uvarint(b)
		if n <= 0 {
			return errGeo
		}
		b = b[n:]
		var body []byte
		switch tag & 7 {
		case 0:
		case 2:
			if value > uint64(len(b)) {
				return errGeo
			}
			body, b = b[:value], b[value:]
		default:
			return errGeo
		}
		if !fn(int(tag>>3), body, value) {
			return nil
		}
	}
	return nil
}

// geoFile gives the entries of one of the files by their codes.
type geoFile map[string][]byte

func openGeo(assets, name string) (geoFile, error) {
	data, err := os.ReadFile(filepath.Join(assets, name))
	if err != nil {
		return nil, err
	}
	file := geoFile{}
	err = fields(data, func(num int, entry []byte, _ uint64) bool {
		if num == 1 {
			fields(entry, func(num int, code []byte, _ uint64) bool {
				if num == 1 {
					file[strings.ToLower(string(code))] = entry
				}
				return num != 1
			})
		}
		return true
	})
	return file, err
}

// Domains is a set of domain rules.
type Domains struct {
	exact    []uint64 // full names and, with a dot in front, names with all below them
	keywords []string
	patterns []*regexp.Regexp
}

// hash is FNV-1a. A set of 300 thousand names has one chance in 10^13 to take a wrong one for its own.
func hash(prefix byte, name string) uint64 {
	h := (uint64(14695981039346656037) ^ uint64(prefix)) * 1099511628211
	for i := range len(name) {
		h = (h ^ uint64(name[i])) * 1099511628211
	}
	return h
}

func (d *Domains) root(name string)    { d.exact = append(d.exact, hash('.', name)) }
func (d *Domains) full(name string)    { d.exact = append(d.exact, hash('=', name)) }
func (d *Domains) keyword(part string) { d.keywords = append(d.keywords, part) }
func (d *Domains) pattern(text string) error {
	pattern, err := regexp.Compile(text)
	d.patterns = append(d.patterns, pattern)
	return err
}

// add puts the domains of an entry of geosite.dat in, those with all the attributes.
func (d *Domains) add(entry []byte, attributes []string) (err error) {
	broken := fields(entry, func(num int, domain []byte, _ uint64) bool {
		if num != 2 {
			return true
		}
		kind, value, has := uint64(0), "", 0
		err = fields(domain, func(num int, body []byte, number uint64) bool {
			switch num {
			case 1:
				kind = number
			case 2:
				value = strings.ToLower(string(body))
			case 3:
				fields(body, func(num int, name []byte, _ uint64) bool {
					if num == 1 && slices.Contains(attributes, string(name)) {
						has++
					}
					return num != 1
				})
			}
			return true
		})
		if err != nil || has < len(attributes) {
			return err == nil
		}
		switch kind {
		case 0:
			d.keyword(value)
		case 1:
			err = d.pattern(value)
		case 2:
			d.root(value)
		case 3:
			d.full(value)
		default:
			err = errGeo
		}
		return err == nil
	})
	return errors.Join(err, broken)
}

func (d *Domains) done() {
	slices.Sort(d.exact)
	d.exact = slices.Clip(slices.Compact(d.exact))
}

func (d *Domains) has(name string) bool {
	if name == "" {
		return false
	}
	find := func(h uint64) bool { _, found := slices.BinarySearch(d.exact, h); return found }
	if find(hash('=', name)) {
		return true
	}
	for rest := name; rest != ""; {
		if find(hash('.', rest)) {
			return true
		}
		_, rest, _ = strings.Cut(rest, ".")
	}
	return slices.ContainsFunc(d.keywords, func(part string) bool { return strings.Contains(name, part) }) ||
		slices.ContainsFunc(d.patterns, func(p *regexp.Regexp) bool { return p.MatchString(name) })
}

// Networks is a set of addresses: sorted ranges that do not overlap.
type Networks struct {
	ranges []addresses
	except []*Networks // everything but these
}

type addresses struct{ first, last netip.Addr }

func (n *Networks) prefix(p netip.Prefix) {
	p = p.Masked()
	last := p.Addr().AsSlice()
	for bit := p.Bits(); bit < len(last)*8; bit++ {
		last[bit/8] |= 0x80 >> (bit % 8)
	}
	end, _ := netip.AddrFromSlice(last)
	n.ranges = append(n.ranges, addresses{p.Addr(), end})
}

// add puts the networks of an entry of geoip.dat in.
func (n *Networks) add(entry []byte) error {
	good, reverse := true, false
	err := fields(entry, func(num int, cidr []byte, number uint64) bool {
		if num == 3 && number != 0 {
			reverse = true
		}
		if num != 2 {
			return true
		}
		var ip netip.Addr
		var bits uint64
		fields(cidr, func(num int, body []byte, number uint64) bool {
			if num == 1 {
				ip, _ = netip.AddrFromSlice(body)
			} else if num == 2 {
				bits = number
			}
			return true
		})
		prefix, err := ip.Prefix(int(min(bits, 129)))
		if good = err == nil; good {
			n.prefix(prefix)
		}
		return good
	})
	if err != nil || !good || reverse {
		return errGeo
	}
	return nil
}

func (n *Networks) done() {
	slices.SortFunc(n.ranges, func(a, b addresses) int { return a.first.Compare(b.first) })
	kept := n.ranges[:0]
	for _, next := range n.ranges {
		if i := len(kept) - 1; i >= 0 && next.first.BitLen() == kept[i].last.BitLen() && next.first.Compare(kept[i].last) <= 0 {
			if next.last.Compare(kept[i].last) > 0 {
				kept[i].last = next.last
			}
			continue
		}
		kept = append(kept, next)
	}
	n.ranges = slices.Clip(kept)
}

func (n *Networks) has(ip netip.Addr) bool {
	if !ip.IsValid() {
		return false
	}
	i, found := slices.BinarySearchFunc(n.ranges, ip, func(a addresses, ip netip.Addr) int { return a.first.Compare(ip) })
	if found || i > 0 && n.ranges[i-1].last.BitLen() == ip.BitLen() && ip.Compare(n.ranges[i-1].last) <= 0 {
		return true
	}
	return slices.ContainsFunc(n.except, func(other *Networks) bool { return !other.has(ip) })
}
