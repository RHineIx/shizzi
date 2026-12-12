package datapath

import (
	"net"
	"testing"
)

func TestTCPConnectionsRetireOnNetworkChange(t *testing.T) {
	connections := newTCPConnections()
	old, peer := net.Pipe()
	defer peer.Close()
	if !connections.track(old, connections.currentGeneration()) {
		t.Fatal("could not track initial connection")
	}

	staleGeneration := connections.currentGeneration()
	connections.retireAll()
	if _, err := old.Write([]byte("x")); err == nil {
		t.Fatal("old upstream socket survived the network change")
	}
	if connections.track(old, staleGeneration) {
		t.Fatal("accepted a dial that finished after the network change")
	}

	current, currentPeer := net.Pipe()
	defer currentPeer.Close()
	if !connections.track(current, connections.currentGeneration()) {
		t.Fatal("rejected a connection on the new network")
	}
	connections.close()
	if _, err := current.Write([]byte("x")); err == nil {
		t.Fatal("stop left an upstream socket open")
	}
	if connections.track(current, connections.currentGeneration()) {
		t.Fatal("accepted a connection after stop")
	}
}
