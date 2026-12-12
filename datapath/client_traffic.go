package datapath

import (
	"encoding/json"
	"sort"
	"sync"
)

// ClientTraffic counts forwarded TCP and UDP payload bytes by client IP.
// The bound prevents spoofed source addresses from growing the table forever.
type clientTraffic struct {
	mu sync.Mutex
	clients map[string]*trafficCount
}

type trafficCount struct {
	Address string `json:"address"`
	Up int64 `json:"up"`
	Down int64 `json:"down"`
}

const maxTrackedClients = 256

func newClientTraffic() *clientTraffic {
	return &clientTraffic{clients: make(map[string]*trafficCount)}
}

func (t *clientTraffic) add(address string, up, down int64) {
	if t == nil || (up <= 0 && down <= 0) { return }
	t.mu.Lock()
	defer t.mu.Unlock()
	entry := t.clients[address]
	if entry == nil {
		if len(t.clients) >= maxTrackedClients { return }
		entry = &trafficCount{Address: address}
		t.clients[address] = entry
	}
	entry.Up += up
	entry.Down += down
}

func (t *clientTraffic) snapshot() string {
	if t == nil { return "[]" }
	t.mu.Lock()
	entries := make([]trafficCount, 0, len(t.clients))
	for _, entry := range t.clients { entries = append(entries, *entry) }
	t.mu.Unlock()
	sort.Slice(entries, func(i, j int) bool { return entries[i].Address < entries[j].Address })
	encoded, err := json.Marshal(entries)
	if err != nil { return "[]" }
	return string(encoded)
}
