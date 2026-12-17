package main

import (
	"errors"
	"net"
	"slices"
	"testing"
)

func TestServerName(t *testing.T) {
	for in, want := range map[string]string{
		"Coco":         "Coco",
		" fnos.local ": "fnos",
		"":             "TrackFerry",
		"localhost":    "TrackFerry",
		"3f2a9c01be47": "TrackFerry",
		"3f2a9c01be473f2a9c01be473f2a9c01be473f2a9c01be473f2a9c01be47aaaa": "TrackFerry",
		"书房的飞牛": "书房的飞牛",
	} {
		if got := serverName(func() (string, error) { return in, nil }); got != want {
			t.Errorf("%q: got %q, want %q", in, got, want)
		}
	}
	if got := serverName(func() (string, error) { return "Coco", errors.New("no") }); got != "TrackFerry" {
		t.Errorf("error: got %q", got)
	}
}

func TestMDNSTXTRecords(t *testing.T) {
	got := mdnsTXTRecords("pin1234567890", "客厅 NAS", "1.2.3", "srv-uuid-001", 18561)
	want := []string{
		"protocol=1",
		"id=pin1234567890",
		"name=客厅 NAS",
		"version=1.2.3",
		"port=18561",
		"client_proto=1",
		"server_id=srv-uuid-001",
	}
	if !slices.Equal(got, want) {
		t.Fatalf("mdnsTXTRecords = %v, want %v", got, want)
	}
	// 默认主端口回退 18561
	gotDefault := mdnsTXTRecords("pin", "TrackFerry", "1.0.0", "srv-2", 0)
	if !slices.Contains(gotDefault, "port=18561") || !slices.Contains(gotDefault, "client_proto=1") || !slices.Contains(gotDefault, "server_id=srv-2") {
		t.Fatalf("default port fallback failed: %v", gotDefault)
	}
}

func TestLANAddressesSkipsContainerBridges(t *testing.T) {
	up := net.FlagUp | net.FlagMulticast
	all := []lanInterface{
		{iface: net.Interface{Name: "lo", Flags: up | net.FlagLoopback}, ips: []net.IP{net.ParseIP("127.0.0.1")}},
		{iface: net.Interface{Name: "docker0", Flags: up}, ips: []net.IP{net.ParseIP("172.17.0.1")}},
		{iface: net.Interface{Name: "br-1a2b3c", Flags: up}, ips: []net.IP{net.ParseIP("172.18.0.1")}},
		{iface: net.Interface{Name: "veth12ab", Flags: up}, ips: []net.IP{net.ParseIP("169.254.3.3")}},
		{iface: net.Interface{Name: "eth0", Flags: up}, ips: []net.IP{net.ParseIP("192.168.31.20")}},
		{iface: net.Interface{Name: "eth1", Flags: net.FlagMulticast}, ips: []net.IP{net.ParseIP("10.0.0.5")}},
	}
	ifaces, ips := lanAddresses(all, net.IPv4zero)
	if len(ips) != 1 || ips[0] != "192.168.31.20" || len(ifaces) != 1 || ifaces[0].Name != "eth0" {
		t.Fatalf("got %v %v", ifaces, ips)
	}
	// 只绑了某个地址时只广播那一个
	if _, ips := lanAddresses(all, net.ParseIP("10.0.0.5")); len(ips) != 1 || ips[0] != "10.0.0.5" {
		t.Fatalf("bound fallback %v", ips)
	}
	// 只剩容器网桥时退回到原来的做法，不至于完全搜不到
	if _, ips := lanAddresses(all[:2], net.IPv4zero); len(ips) != 1 || ips[0] != "172.17.0.1" {
		t.Fatalf("fallback %v", ips)
	}
}
