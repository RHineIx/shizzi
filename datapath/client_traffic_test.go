package datapath

import (
	"encoding/json"
	"fmt"
	"sync"
	"testing"
)

func TestClientTrafficConcurrentAndBounded(t *testing.T) {
	traffic := newClientTraffic()
	var workers sync.WaitGroup
	for i := 0; i < 20; i++ {
		workers.Add(1)
		go func() {
			defer workers.Done()
			traffic.add("192.0.2.10", 5, 3)
		}()
	}
	workers.Wait()
	for i := 0; i < maxTrackedClients+10; i++ {
		traffic.add(fmt.Sprintf("2001:db8::%x", i), 1, 0)
	}
	var entries []trafficCount
	if err := json.Unmarshal([]byte(traffic.snapshot()), &entries); err != nil { t.Fatal(err) }
	if len(entries) != maxTrackedClients { t.Fatalf("got %d clients", len(entries)) }
	for _, entry := range entries {
		if entry.Address == "192.0.2.10" && (entry.Up != 100 || entry.Down != 60) {
			t.Fatalf("incorrect concurrent totals: %+v", entry)
		}
	}
}
