package sshpool

import (
	"bytes"
	"crypto/ed25519"
	"crypto/rand"
	"crypto/x509"
	"encoding/pem"
	"testing"

	"golang.org/x/crypto/ssh"
)

func TestAuthMethodPrivateKeysAndCredentialClearing(t *testing.T) {
	_, key, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	defer clear(key)
	const passphrase = " key passphrase ✓ "
	openSSH, err := ssh.MarshalPrivateKey(key, "test key")
	if err != nil {
		t.Fatal(err)
	}
	encrypted, err := ssh.MarshalPrivateKeyWithPassphrase(key, "test key", []byte(passphrase))
	if err != nil {
		t.Fatal(err)
	}
	pkcs8, err := x509.MarshalPKCS8PrivateKey(key)
	if err != nil {
		t.Fatal(err)
	}
	plainPEM := pem.EncodeToMemory(openSSH)
	encryptedPEM := pem.EncodeToMemory(encrypted)
	for _, test := range []struct {
		name       string
		key        []byte
		passphrase string
		want       string
	}{
		{name: "OpenSSH without passphrase", key: plainPEM},
		{name: "unencrypted key ignores stale passphrase", key: plainPEM, passphrase: passphrase},
		{name: "PKCS8 PEM", key: pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: pkcs8})},
		{name: "encrypted OpenSSH", key: encryptedPEM, passphrase: passphrase},
		{name: "wrong passphrase", key: encryptedPEM, passphrase: "wrong", want: "key_passphrase"},
		{name: "missing passphrase", key: encryptedPEM, want: "key_passphrase_required"},
		{name: "invalid key", key: []byte("not a private key"), passphrase: passphrase, want: "key"},
		{name: "no credential", want: "credentials"},
	} {
		t.Run(test.name, func(t *testing.T) {
			key := bytes.Clone(test.key)
			passphrase := []byte(test.passphrase)
			method, code := (Config{PrivateKey: key, Passphrase: passphrase}).authMethod()
			if code != test.want || (method != nil) != (test.want == "") {
				t.Fatalf("auth status = %q with method present = %v, want %q", code, method != nil, test.want)
			}
			if !bytes.Equal(key, make([]byte, len(key))) || !bytes.Equal(passphrase, make([]byte, len(passphrase))) {
				t.Fatal("private key or passphrase buffer was left uncleared")
			}
		})
	}
}
