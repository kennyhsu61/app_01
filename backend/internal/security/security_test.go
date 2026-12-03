package security

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"strconv"
	"testing"
	"time"
)

func TestPassword(t *testing.T) {
	p := Argon2Params{Time: 1, Memory: 8 * 1024, Threads: 1, KeyLen: 32, SaltLen: 16}
	h, _ := HashPassword("abc12345", p)
	if ok, err := VerifyPassword("abc12345", h); !ok || err != nil {
		t.Fatal("verify should succeed", err)
	}
	if ok, _ := VerifyPassword("abc12346", h); ok {
		t.Fatal("wrong password accepted")
	}
}

func TestPoW(t *testing.T) {
	nonce, diff := RandomHex(16), 12
	for n := 0; ; n++ {
		s := strconv.Itoa(n)
		sum := sha256.Sum256([]byte(nonce + ":" + s))
		if LeadingZeroBits(sum[:]) >= diff {
			if !VerifyPoW(nonce, s, diff) {
				t.Fatal("valid solution rejected")
			}
			return
		}
	}
}

func TestECDSA(t *testing.T) {
	k, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	der, _ := x509.MarshalPKIXPublicKey(&k.PublicKey)
	pub, err := ParseECPublicKey(der)
	if err != nil {
		t.Fatal(err)
	}
	msg := []byte("login|abc|nonce|device")
	h := sha256.Sum256(msg)
	sig, _ := ecdsa.SignASN1(rand.Reader, k, h[:])
	if !VerifySignature(pub, msg, sig) {
		t.Fatal("signature rejected")
	}
	if VerifySignature(pub, []byte("tampered"), sig) {
		t.Fatal("tampered accepted")
	}
}

func TestJWT(t *testing.T) {
	m := NewTokenMaker("0123456789abcdef0123456789abcdef", "test", time.Minute)
	tok, _ := m.Issue(42, "sid1")
	c, err := m.Parse(tok)
	if err != nil || c.Subject != "42" || c.SessionID != "sid1" {
		t.Fatal("parse failed", err)
	}
	if _, err := NewTokenMaker("ffffffffffffffffffffffffffffffff", "test", time.Minute).Parse(tok); err == nil {
		t.Fatal("wrong secret accepted")
	}
}
