package datapath

import (
	"net"
	"sync"
)

// tcpConnections tracks upstream sockets so a VPN change cannot leave an
// established TCP flow on the previous network. A generation also rejects a
// dial that finishes after SetNetwork has retired the previous flows.
type tcpConnections struct {
	mu         sync.Mutex
	generation uint64
	closed     bool
	conns      map[net.Conn]struct{}
}

func newTCPConnections() *tcpConnections {
	return &tcpConnections{conns: make(map[net.Conn]struct{})}
}

func (t *tcpConnections) currentGeneration() uint64 {
	t.mu.Lock()
	defer t.mu.Unlock()
	return t.generation
}

func (t *tcpConnections) track(conn net.Conn, generation uint64) bool {
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.closed || generation != t.generation {
		return false
	}
	t.conns[conn] = struct{}{}
	return true
}

func (t *tcpConnections) untrack(conn net.Conn) {
	t.mu.Lock()
	delete(t.conns, conn)
	t.mu.Unlock()
}

func (t *tcpConnections) retireAll() {
	t.mu.Lock()
	t.generation++
	retired := t.conns
	t.conns = make(map[net.Conn]struct{})
	t.mu.Unlock()
	for conn := range retired {
		conn.Close()
	}
}

func (t *tcpConnections) close() {
	t.mu.Lock()
	t.closed = true
	retired := t.conns
	t.conns = nil
	t.mu.Unlock()
	for conn := range retired {
		conn.Close()
	}
}
