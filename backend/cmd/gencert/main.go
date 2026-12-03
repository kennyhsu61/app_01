// 產生自簽 HTTPS 憑證（ECDSA P-256，SAN 為指定 IP / 網域）
//
//	go run ./cmd/gencert -hosts 180.176.144.69,192.168.0.17,127.0.0.1 -out certs -days 3650
//
// 產出 certs/server.crt（公開，要放進 APP：android/app/src/main/res/raw/server_cert.crt）
//
//	certs/server.key（私鑰，只留在伺服器，不可外流）
//
// APP 只信任這一張憑證（等同憑證綁定），所以不需要公開 CA；更換憑證後 APP 必須重新打包。
package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/pem"
	"flag"
	"fmt"
	"math/big"
	"net"
	"os"
	"path/filepath"
	"strings"
	"time"
)

func main() {
	hosts := flag.String("hosts", "", "憑證適用的 IP / 網域，逗號分隔")
	out := flag.String("out", "certs", "輸出資料夾")
	days := flag.Int("days", 3650, "有效天數")
	force := flag.Bool("force", false, "覆蓋既有憑證")
	flag.Parse()
	if *hosts == "" {
		fmt.Fprintln(os.Stderr, "請指定 -hosts")
		os.Exit(2)
	}
	crtPath, keyPath := filepath.Join(*out, "server.crt"), filepath.Join(*out, "server.key")
	if _, err := os.Stat(keyPath); err == nil && !*force {
		fmt.Fprintln(os.Stderr, keyPath+" 已存在（更換憑證後 APP 必須重新打包；確定要換請加 -force）")
		os.Exit(1)
	}
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	check(err)
	serial, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 127))
	check(err)
	tpl := &x509.Certificate{
		SerialNumber:          serial,
		Subject:               pkix.Name{CommonName: "game-member-api", Organization: []string{"GameMember"}},
		NotBefore:             time.Now().Add(-time.Hour),
		NotAfter:              time.Now().AddDate(0, 0, *days),
		KeyUsage:              x509.KeyUsageDigitalSignature,
		ExtKeyUsage:           []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		BasicConstraintsValid: true,
	}
	for _, h := range strings.Split(*hosts, ",") {
		if h = strings.TrimSpace(h); h == "" {
			continue
		}
		if ip := net.ParseIP(h); ip != nil {
			tpl.IPAddresses = append(tpl.IPAddresses, ip)
		} else {
			tpl.DNSNames = append(tpl.DNSNames, h)
		}
	}
	tpl.Subject.CommonName = strings.Split(*hosts, ",")[0]
	der, err := x509.CreateCertificate(rand.Reader, tpl, tpl, &key.PublicKey, key)
	check(err)
	kb, err := x509.MarshalPKCS8PrivateKey(key)
	check(err)
	check(os.MkdirAll(*out, 0o700))
	check(os.WriteFile(crtPath, pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}), 0o644))
	check(os.WriteFile(keyPath, pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: kb}), 0o600))
	fmt.Println("OK", crtPath, keyPath, "hosts:", *hosts, "expires:", tpl.NotAfter.Format("2006-01-02"))
}

func check(err error) {
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}
