package datapath

import (
	"io"
	"net"
	"strconv"
	"time"

	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/udp"
	"gvisor.dev/gvisor/pkg/waiter"
)

const (
	// maxInFlightTCP bounds half-open connections the forwarder will track.
	// Tethered clients are few; this exists to cap memory under a SYN flood
	// from a misbehaving client, not to shape normal traffic.
	maxInFlightTCP = 512

	// rcvWnd of 0 lets netstack pick its default receive window.
	defaultRcvWnd = 0

	// dialTimeout bounds how long a client waits for an unreachable host.
	dialTimeout = 10 * time.Second

	// udpFlowTimeout closes an idle UDP association. DNS exchanges finish in
	// milliseconds; QUIC keeps its own keepalives well inside this.
	udpFlowTimeout = 60 * time.Second
)

// installForwarders routes inbound flows to userspace handlers.
//
// Without these the stack silently drops every packet: nothing is listening on
// the addresses tethered clients dial, because those addresses belong to hosts
// out on the internet rather than to this stack.
//
// network reports the handle dials are pinned to. The returned mapper lets
// the session retire UDP mappings when that changes.
func installForwarders(netStack *stack.Stack, dialer *net.Dialer, network func() uint64, traffic *clientTraffic, connections *tcpConnections) *udpMapper {
	tcpForwarder := tcp.NewForwarder(netStack, defaultRcvWnd, maxInFlightTCP,
		func(request *tcp.ForwarderRequest) { forwardTCP(request, dialer, traffic, connections) })
	netStack.SetTransportProtocolHandler(tcp.ProtocolNumber, tcpForwarder.HandlePacket)

	mapper := newUDPMapper(dialer, udpFlowTimeout, network)
	mapper.traffic = traffic
	udpForwarder := udp.NewForwarder(netStack, mapper.forward)
	netStack.SetTransportProtocolHandler(udp.ProtocolNumber, udpForwarder.HandlePacket)
	return mapper
}

// forwardTCP proxies one client connection to its intended destination.
//
// The upstream socket is dialed before the client endpoint is created, so a
// refused or unreachable destination sends the client a RST rather than
// completing a handshake that then dies.
func forwardTCP(request *tcp.ForwarderRequest, dialer *net.Dialer, traffic *clientTraffic, connections *tcpConnections) {
	id := request.ID()
	address := addressString(id.RemoteAddress)
	generation := connections.currentGeneration()

	upstream, err := dialer.Dial("tcp", destinationOf(id))
	if err != nil {
		request.Complete(true)
		return
	}
	if !connections.track(upstream, generation) {
		upstream.Close()
		request.Complete(true)
		return
	}

	var queue waiter.Queue
	endpoint, tcpipErr := request.CreateEndpoint(&queue)
	if tcpipErr != nil {
		connections.untrack(upstream)
		upstream.Close()
		request.Complete(true)
		return
	}
	request.Complete(false)

	client := gonet.NewTCPConn(&queue, endpoint)
	go func() {
		defer connections.untrack(upstream)
		relay(client, upstream, address, traffic)
	}()
}

// relay copies bytes both ways until either side finishes, then closes both.
//
// Half-close is deliberately not propagated: a client that shuts down its write
// side still expects to read the response, but tracking that per direction adds
// state this prototype does not need. Both sides close when either completes.
func relay(client, upstream net.Conn, address string, traffic *clientTraffic) {
	defer client.Close()
	defer upstream.Close()

	done := make(chan struct{}, 2)

	go func() {
		io.Copy(trafficWriter{upstream, traffic, address, true}, client)
		done <- struct{}{}
	}()
	go func() {
		io.Copy(trafficWriter{client, traffic, address, false}, upstream)
		done <- struct{}{}
	}()

	<-done
}

type trafficWriter struct {
	writer io.Writer
	traffic *clientTraffic
	address string
	isUp bool
}

func (w trafficWriter) Write(data []byte) (int, error) {
	n, err := w.writer.Write(data)
	if w.isUp { w.traffic.add(w.address, int64(n), 0) } else { w.traffic.add(w.address, 0, int64(n)) }
	return n, err
}

// maxDatagramSize is large enough for any UDP payload a client can send
// through a 1500-byte-MTU link without fragmentation surprises.
const maxDatagramSize = 65535

// destinationOf renders the address a flow was actually addressed to.
//
// LocalAddress is the destination from the stack's perspective: the client
// dialed it, and this stack received it only because the NIC is promiscuous.
func destinationOf(id stack.TransportEndpointID) string {
	return net.JoinHostPort(
		addressString(id.LocalAddress),
		strconv.Itoa(int(id.LocalPort)),
	)
}

func addressString(address tcpip.Address) string {
	return net.IP(address.AsSlice()).String()
}
