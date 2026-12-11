package sshpool

import (
	"crypto/x509"
	"errors"

	"golang.org/x/crypto/ssh"
)

func (c Config) authMethod() (ssh.AuthMethod, string) {
	// The parser does not retain the input PEM or passphrase in the returned signer.
	defer clear(c.PrivateKey)
	defer clear(c.Passphrase)
	if len(c.PrivateKey) == 0 {
		if len(c.Password) == 0 {
			return nil, "credentials"
		}
		password := c.Password
		return ssh.PasswordCallback(func() (string, error) { return string(password), nil }), ""
	}

	signer, err := ssh.ParsePrivateKey(c.PrivateKey)
	var encrypted *ssh.PassphraseMissingError
	if errors.As(err, &encrypted) {
		if len(c.Passphrase) == 0 {
			return nil, "key_passphrase_required"
		}
		signer, err = ssh.ParsePrivateKeyWithPassphrase(c.PrivateKey, c.Passphrase)
		if errors.Is(err, x509.IncorrectPasswordError) {
			return nil, "key_passphrase"
		}
	}
	if err != nil {
		return nil, "key"
	}
	return ssh.PublicKeys(signer), ""
}
