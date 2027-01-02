package kit

import (
	"bytes"
	"encoding/json"
	"errors"
	"net/netip"
	"strings"
)

// Hop is a server as a profile describes it, for the cores that do not read the format of Xray. Everything
// a profile may say is listed here: one with anything else is refused rather than used halfway, as in
// checkOutbound of config.go.
type Hop struct {
	Protocol string // vless, vmess, trojan or hysteria
	Address  netip.AddrPort
	ID       string // of vless and vmess
	Password string // of trojan and hysteria
	Flow     string
	// Of the payload: of vless "none" or a key, of vmess a cipher.
	Encryption string
	Network    string // tcp, ws, grpc, xhttp or hysteria
	TLS        *TLS
	Reality    *Reality
	WS         WS
	GRPC       GRPC
	XHTTP      XHTTP
}

type TLS struct {
	ServerName        string `json:"serverName"`
	Fingerprint       string `json:"fingerprint"`
	ALPN              list   `json:"alpn"`
	MinVersion        string `json:"minVersion"`
	SessionResumption bool   `json:"enableSessionResumption"`
	Insecure          bool   `json:"allowInsecure"`
	Pins              string `json:"pinnedPeerCertSha256"`
}

// list may also be written as a text with commas.
type list []string

func (l *list) UnmarshalJSON(raw []byte) error {
	var text string
	if json.Unmarshal(raw, &text) == nil {
		if *l = nil; text != "" {
			*l = strings.Split(text, ",")
		}
		return nil
	}
	return json.Unmarshal(raw, (*[]string)(l))
}

type Reality struct {
	ServerName  string `json:"serverName"`
	Fingerprint string `json:"fingerprint"`
	PublicKey   string `json:"publicKey"`
	Password    string `json:"password"` // the newer name of publicKey
	ShortID     string `json:"shortId"`
	SpiderX     string `json:"spiderX"`
	MLDSA65     string `json:"mldsa65Verify"`
}

type WS struct {
	Host    string            `json:"host"`
	Path    string            `json:"path"`
	Headers map[string]string `json:"headers"`
}

type GRPC struct {
	ServiceName string `json:"serviceName"`
	Authority   string `json:"authority"`
	MultiMode   bool   `json:"multiMode"`
}

type XHTTP struct {
	Host string `json:"host"`
	Path string `json:"path"`
	Mode string `json:"mode"`
}

type user struct {
	ID         string `json:"id"`
	Password   string `json:"password"`
	Flow       string `json:"flow"`
	Encryption string `json:"encryption"`
	Security   string `json:"security"`
	Level      int    `json:"level"`
	Email      string `json:"email"`
	AlterID    int    `json:"alterId"`
}

type peer struct {
	user
	Address string `json:"address"`
	Port    uint16 `json:"port"`
	Version int    `json:"version"`
	Users   []user `json:"users"`
}

type outbound struct {
	Protocol string `json:"protocol"`
	Tag      string `json:"tag"`
	Settings struct {
		peer
		VNext   []peer `json:"vnext"`
		Servers []peer `json:"servers"`
	} `json:"settings"`
	Stream struct {
		Network  string   `json:"network"`
		Security string   `json:"security"`
		TLS      *TLS     `json:"tlsSettings"`
		Reality  *Reality `json:"realitySettings"`
		WS       WS       `json:"wsSettings"`
		GRPC     GRPC     `json:"grpcSettings"`
		XHTTP    XHTTP    `json:"xhttpSettings"`
		Hysteria struct {
			Auth    string `json:"auth"`
			Version int    `json:"version"`
		} `json:"hysteriaSettings"`
	} `json:"streamSettings"`
}

var errProfile = errors.New("профиль отклонён проверкой")

// Hops reads a profile: the entry first and the exit last. Without "chain" only the first outbound counts.
func Hops(raw []byte) ([]Hop, error) {
	var profile struct {
		Chain     bool              `json:"chain"`
		Outbounds []json.RawMessage `json:"outbounds"`
	}
	if len(raw) > 1<<20 || json.Unmarshal(raw, &profile) != nil || len(profile.Outbounds) == 0 || len(profile.Outbounds) > 32 {
		return nil, errProfile
	}
	if !profile.Chain {
		profile.Outbounds = profile.Outbounds[:1]
	} else if len(profile.Outbounds) < 2 {
		return nil, errProfile
	}
	var hops []Hop
	for _, raw := range profile.Outbounds {
		hop, err := readHop(raw)
		if err != nil {
			return nil, err
		}
		hops = append(hops, hop)
	}
	return hops, nil
}

func readHop(raw []byte) (hop Hop, err error) {
	var o outbound
	strict := json.NewDecoder(bytes.NewReader(raw))
	strict.DisallowUnknownFields()
	if strict.Decode(&o) != nil {
		return hop, errProfile
	}
	server := o.Settings.peer
	switch lists := append(o.Settings.VNext, o.Settings.Servers...); len(lists) {
	case 0:
	case 1:
		server = lists[0]
	default:
		return hop, errProfile
	}
	who := server.user
	switch len(server.Users) {
	case 0:
	case 1:
		who = server.Users[0]
	default:
		return hop, errProfile
	}
	ip, err := netip.ParseAddr(server.Address)
	if err != nil || !ip.IsGlobalUnicast() || ip.Zone() != "" || server.Port == 0 {
		return hop, errProfile
	}
	s := &o.Stream
	hop = Hop{Protocol: o.Protocol, Address: netip.AddrPortFrom(ip.Unmap(), server.Port), ID: who.ID,
		Password: who.Password, Flow: who.Flow, Encryption: who.Encryption, Network: s.Network, WS: s.WS, GRPC: s.GRPC, XHTTP: s.XHTTP}
	if hop.Network == "" || hop.Network == "raw" {
		hop.Network = "tcp"
	}
	switch s.Security {
	case "tls":
		if hop.TLS = s.TLS; hop.TLS == nil {
			hop.TLS = &TLS{}
		}
		if hop.TLS.Insecure || strings.EqualFold(hop.TLS.Fingerprint, "unsafe") {
			return hop, errProfile
		}
	case "reality":
		if hop.Reality = s.Reality; hop.Reality == nil {
			return hop, errProfile
		}
		if hop.Reality.PublicKey == "" {
			hop.Reality.PublicKey = hop.Reality.Password
		}
	default:
		return hop, errProfile
	}
	good := false
	switch hop.Protocol {
	case "vless":
		good = hop.ID != ""
	case "vmess":
		hop.Encryption = who.Security
		good = hop.ID != "" && who.AlterID == 0
	case "trojan":
		good = hop.Password != ""
	case "hysteria":
		hop.Password = s.Hysteria.Auth
		good = hop.Password != "" && s.Hysteria.Version == 2 && hop.TLS != nil && hop.Network == "hysteria"
	}
	switch hop.Network {
	case "tcp", "ws", "grpc":
	case "xhttp":
		good = good && hop.Reality != nil
	case "hysteria":
		good = good && hop.Protocol == "hysteria"
	default:
		good = false
	}
	if !good {
		return hop, errProfile
	}
	return hop, nil
}
