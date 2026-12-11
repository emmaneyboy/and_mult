package sshpool

import (
	"errors"

	"golang.org/x/crypto/ssh"
)

func (c Config) authMethod() (ssh.AuthMethod, string) {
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
			return nil, "key_passphrase"
		}
		signer, err = ssh.ParsePrivateKeyWithPassphrase(c.PrivateKey, c.Passphrase)
		if err != nil {
			return nil, "key_passphrase"
		}
	}
	if err != nil {
		return nil, "key"
	}
	return ssh.PublicKeys(signer), ""
}
