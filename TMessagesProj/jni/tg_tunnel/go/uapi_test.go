package main

import (
	"crypto/ecdh"
	"encoding/hex"
	"fmt"
	"net"
	"net/netip"
	"strings"
	"testing"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/conn"
	"github.com/amnezia-vpn/amneziawg-go/v3/device"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun/netstack"
)

const awg31DeviceOptions = "header_protection_key=" +
	"0404040404040404040404040404040404040404040404040404040404040404\n" +
	"content_padding_addition=10-20\n" +
	"rekey_after_time=110-130\n" +
	"rekey_timeout=5-7\n" +
	"reject_after_time=180\n" +
	"keepalive_timeout=8-12\n" +
	"max_handshake_attempts=20\n" +
	"random_trailers=true\n" +
	"disable_cookies=true\n"

func TestAmneziaWGUAPIAcceptedByPinnedRuntime(t *testing.T) {
	local, err := parseAddrs([]string{"10.0.0.2/32"})
	if err != nil {
		t.Fatalf("parseAddrs failed: %v", err)
	}
	tunDev, _, err := netstack.CreateNetTUN(local, nil, 1420)
	if err != nil {
		t.Fatalf("CreateNetTUN failed: %v", err)
	}
	dev := device.NewDevice(tunDev, conn.NewDefaultBind(), device.NewLogger(device.LogLevelError, "Telegram/AmneziaWG test: "))
	defer dev.Close()

	base := strings.Join([]string{
		"private_key=" + hexKey("01"),
		"replace_peers=true",
		"jc=4",
		"jmin=50",
		"jmax=100",
		"s1=87",
		"s2=65",
		"s3=43",
		"s4=21",
		"h1=1000000000-1000000001",
		"h2=2000000000-2000000002",
		"h3=3000000000-3000000003",
		"h4=4000000000-4000000004",
		"i1=<b f6ab><d ignored><ds ignored><dz 2><t ignored>",
		"i2=<r 8>",
		"i3=<rd 4>",
		"i4=<rc 5>",
		"i5=<b 0x0a0b>",
	}, "\n") + "\n"
	peer := "public_key=" + hexKey("02") + "\nendpoint=127.0.0.1:51820\n" +
		"replace_allowed_ips=true\nallowed_ip=0.0.0.0/0\n"

	if err := dev.IpcSet(base + peer + "persistent_keepalive_interval=25\n"); err != nil {
		t.Fatalf("IpcSet rejected AmneziaWG 2.0 UAPI: %v", err)
	}
	if err := dev.IpcSet(base + awg31DeviceOptions + peer + "persistent_keepalive_interval=22-30\n"); err != nil {
		t.Fatalf("IpcSet rejected AmneziaWG 3.1 UAPI: %v", err)
	}
	stored, err := dev.IpcGet()
	if err != nil {
		t.Fatal(err)
	}
	// IpcGet renders boolean values as 1/0, while IpcSet also accepts true/false.
	expected := strings.ReplaceAll(awg31DeviceOptions, "=true\n", "=1\n") + "persistent_keepalive_interval=22-30"
	for _, option := range strings.Split(expected, "\n") {
		if !strings.Contains(stored, option+"\n") {
			t.Errorf("IpcGet missing configured option %q", option)
		}
	}
}

func TestAmneziaWG31TransfersUDPBetweenPeers(t *testing.T) {
	clientAddr := netip.MustParseAddr("10.7.0.2")
	serverAddr := netip.MustParseAddr("10.7.0.1")
	client, clientNet, clientPort := newAmneziaWGTestPeer(t, clientAddr, hexKey("01"))
	server, serverNet, serverPort := newAmneziaWGTestPeer(t, serverAddr, hexKey("02"))
	configureAmneziaWGTestPeer(t, client, hexKey("02"), serverAddr, serverPort)
	configureAmneziaWGTestPeer(t, server, hexKey("01"), clientAddr, clientPort)

	listenAddr := netip.AddrPortFrom(serverAddr, 7777)
	listener, err := serverNet.ListenUDPAddrPort(listenAddr)
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	socket, err := clientNet.DialUDPAddrPort(netip.AddrPort{}, listenAddr)
	if err != nil {
		t.Fatal(err)
	}
	defer socket.Close()
	deadline := time.Now().Add(5 * time.Second)
	if err := listener.SetDeadline(deadline); err != nil {
		t.Fatal(err)
	}
	if err := socket.SetDeadline(deadline); err != nil {
		t.Fatal(err)
	}

	if _, err := socket.Write([]byte("request")); err != nil {
		t.Fatal(err)
	}
	buf := make([]byte, 32)
	n, source, err := listener.ReadFrom(buf)
	if err != nil || string(buf[:n]) != "request" {
		t.Fatalf("server read %q, err=%v", buf[:n], err)
	}
	if _, err := listener.WriteTo([]byte("response"), source); err != nil {
		t.Fatal(err)
	}
	n, err = socket.Read(buf)
	if err != nil || string(buf[:n]) != "response" {
		t.Fatalf("client read %q, err=%v", buf[:n], err)
	}
}

func newAmneziaWGTestPeer(t *testing.T, address netip.Addr, privateKey string) (*device.Device, *netstack.Net, uint16) {
	t.Helper()
	tun, network, err := netstack.CreateNetTUN([]netip.Addr{address}, nil, 1420)
	if err != nil {
		t.Fatal(err)
	}
	bind := &ipv4AmneziaBind{parser: conn.NewDefaultBind()}
	dev := device.NewDevice(tun, bind, device.NewLogger(device.LogLevelSilent, ""))
	t.Cleanup(dev.Close)
	if err := dev.IpcSet("private_key=" + privateKey + "\ns1=24\ns2=24\ns3=24\ns4=24\n" + awg31DeviceOptions); err != nil {
		t.Fatal(err)
	}
	if err := dev.Up(); err != nil {
		t.Fatal(err)
	}
	return dev, network, uint16(bind.conn.LocalAddr().(*net.UDPAddr).Port)
}

func configureAmneziaWGTestPeer(t *testing.T, dev *device.Device, peerPrivateKey string, peerAddr netip.Addr, peerPort uint16) {
	t.Helper()
	key, err := hex.DecodeString(peerPrivateKey)
	if err != nil {
		t.Fatal(err)
	}
	privateKey, err := ecdh.X25519().NewPrivateKey(key)
	if err != nil {
		t.Fatal(err)
	}
	config := fmt.Sprintf("public_key=%x\nendpoint=127.0.0.1:%d\nallowed_ip=%s/32\n",
		privateKey.PublicKey().Bytes(), peerPort, peerAddr)
	if err := dev.IpcSet(config); err != nil {
		t.Fatal(err)
	}
}

func hexKey(byteHex string) string {
	return strings.Repeat(byteHex, 32)
}
