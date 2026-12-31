package com.studyontv.parent.runtime

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class ParentP2pProtocolTest {
    @Test
    fun stunXorMappedAddressIsParsedAndVerified() {
        val tx = ByteArray(12) { (it + 1).toByte() }
        val packet = buildStun(tx, 0x0020)
        val parsed = RemoteP2p.parseStunResponse(packet, tx)
        assertNotNull(parsed)
        assertEquals("203.0.113.9", parsed!!.address.hostAddress)
        assertEquals(45678, parsed.port)

        val mapped = RemoteP2p.parseStunResponse(buildStun(tx, 0x0001), tx)
        assertNotNull(mapped)
        assertEquals("203.0.113.9", mapped!!.address.hostAddress)

        assertNull(RemoteP2p.parseStunResponse(packet, ByteArray(12)))
        assertNull(RemoteP2p.parseStunResponse(packet.copyOf(12), tx))
    }

    @Test
    fun candidateJsonAcceptsOnlyIpv4LiteralsAndValidPorts() {
        val list = listOf(
            RemoteP2p.Candidate("192.168.1.10", 45678),
            RemoteP2p.Candidate("198.51.100.7", 12345)
        )
        assertEquals(list, RemoteP2p.parseCandidates(RemoteP2p.candidatesToJson(list)))

        val bad = JSONArray()
        bad.put(JSONObject().put("a", "evil.example").put("p", 1234))
        bad.put(JSONObject().put("a", "256.1.1.1").put("p", 1234))
        bad.put(JSONObject().put("a", "1.2.3.4").put("p", 0))
        bad.put(JSONObject().put("a", "1.2.3.4").put("p", 70000))
        assertTrue(RemoteP2p.parseCandidates(bad).isEmpty())
    }

    @Test
    fun p2pCryptoBindsPairingKeyRoomDirectionAndDetectsTampering() {
        val pairKey = ByteArray(32) { it.toByte() }
        val room = "0123456789abcdef0123456789abcdef"
        val key = RemoteP2pCrypto.deriveAuthKey(pairKey, room)
        assertEquals("3ca471f8ac4d2662bd7096b05eb12202dfb25b18055b8609e491ebbafe26ead3", hex(key))

        val plaintext = "hello-p2p".toByteArray(Charsets.UTF_8)
        val sealed = RemoteP2pCrypto.seal(key, room, "p2d", plaintext)
        val opened = RemoteP2pCrypto.open(key, room, "p2d", sealed)
        assertNotNull(opened)
        assertArrayEquals(plaintext, opened!!)
        assertNull(RemoteP2pCrypto.open(key, room, "d2p", sealed))

        val otherKey = RemoteP2pCrypto.deriveAuthKey(ByteArray(32) { (it + 1).toByte() }, room)
        assertNull(RemoteP2pCrypto.open(otherKey, room, "p2d", sealed))

        val tampered = sealed.copyOf()
        tampered[tampered.size - 1] = (tampered[tampered.size - 1].toInt() xor 1).toByte()
        assertNull(RemoteP2pCrypto.open(key, room, "p2d", tampered))

        val sealedAgain = RemoteP2pCrypto.seal(key, room, "p2d", plaintext)
        assertFalse(sealed.copyOfRange(0, 12).contentEquals(sealedAgain.copyOfRange(0, 12)))

        val nonceA = RemoteP2pCrypto.newNonce()
        val nonceB = RemoteP2pCrypto.newNonce()
        assertTrue(RemoteP2pCrypto.isValidNonce(nonceA))
        assertFalse(RemoteP2pCrypto.isValidNonce(nonceA.uppercase()))
        assertTrue(nonceA != nonceB)
        val session = RemoteP2pCrypto.deriveSessionKey(key, room, nonceA, nonceB)
        assertArrayEquals(session, RemoteP2pCrypto.deriveSessionKey(key, room, nonceA, nonceB))
        assertFalse(session.contentEquals(RemoteP2pCrypto.deriveSessionKey(key, room, nonceB, nonceA)))
        assertFalse(session.contentEquals(RemoteP2pCrypto.deriveSessionKey(otherKey, room, nonceA, nonceB)))
        assertFalse(key.contentEquals(RemoteP2pCrypto.deriveProbeKey(key, room)))
        val sealedSession = RemoteP2pCrypto.seal(session, room, "p2d", plaintext)
        assertNull(RemoteP2pCrypto.open(
            RemoteP2pCrypto.deriveSessionKey(key, room, nonceA, RemoteP2pCrypto.newNonce()),
            room, "p2d", sealedSession
        ))
    }

    @Test
    fun udpLoopbackDeliversReliableMessagesBothWays() {
        val linkKey = ByteArray(32) { i -> (i * 7 + 3).toByte() }
        val room = "feedfacecafebeef0123456789abcdef"
        val parentGot = AtomicReference<ByteArray>()
        val deviceGot = AtomicReference<ByteArray>()
        val parentLatch = CountDownLatch(1)
        val deviceLatch = CountDownLatch(1)
        val parent = RemoteP2p(
            RemoteP2p.ROLE_PARENT, linkKey, room,
            onMessage = { bytes -> parentGot.set(bytes); parentLatch.countDown() }
        )
        val device = RemoteP2p(
            RemoteP2p.ROLE_DEVICE, linkKey, room,
            onMessage = { bytes -> deviceGot.set(bytes); deviceLatch.countDown() }
        )
        try {
            assertTrue(parent.startPunch(listOf(RemoteP2p.Candidate("127.0.0.1", device.localPort))))
            assertTrue(device.startPunch(listOf(RemoteP2p.Candidate("127.0.0.1", parent.localPort))))
            assertTrue(waitUntil(5000) { parent.isConnected && device.isConnected })

            val fromParent = ByteArray(5000) { i -> ((i * 31) and 0xFF).toByte() }
            assertTrue(parent.sendMessage(fromParent, 5000))
            assertTrue(deviceLatch.await(5, TimeUnit.SECONDS))
            assertArrayEquals(fromParent, deviceGot.get()!!)

            val fromDevice = ByteArray(40_000) { i -> ((i * 17 + 5) and 0xFF).toByte() }
            assertTrue(device.sendMessage(fromDevice, 12_000))
            assertTrue(parentLatch.await(5, TimeUnit.SECONDS))
            assertArrayEquals(fromDevice, parentGot.get()!!)
        } finally {
            parent.close()
            device.close()
        }
        assertFalse(parent.isConnected)
        assertFalse(device.isConnected)
    }

    @Test
    fun differentLinkKeysCannotEstablishConnection() {
        val room = "feedfacecafebeef0123456789abcdef"
        val parent = RemoteP2p(RemoteP2p.ROLE_PARENT, ByteArray(32) { 1 }, room, onMessage = { })
        val device = RemoteP2p(RemoteP2p.ROLE_DEVICE, ByteArray(32) { 2 }, room, onMessage = { })
        try {
            assertTrue(parent.startPunch(listOf(RemoteP2p.Candidate("127.0.0.1", device.localPort))))
            assertTrue(device.startPunch(listOf(RemoteP2p.Candidate("127.0.0.1", parent.localPort))))
            Thread.sleep(700)
            assertFalse(parent.isConnected)
            assertFalse(device.isConnected)
        } finally {
            parent.close()
            device.close()
        }
    }

    @Test
    fun replayedProbeAloneCannotCompleteNewSession() {
        val pairKey = ByteArray(32) { i -> (i * 3 + 9).toByte() }
        val room = "feedfacecafebeef0123456789abcdef"
        val attacker = DatagramSocket(InetSocketAddress("127.0.0.1", 0))
        val device = RemoteP2p(
            RemoteP2p.ROLE_DEVICE, pairKey, room,
            onMessage = { },
            stunServers = emptyList(),
            socket = DatagramSocket(InetSocketAddress("127.0.0.1", 0))
        )
        try {
            assertTrue(device.startPunch(listOf(RemoteP2p.Candidate("127.0.0.1", attacker.localPort))))
            val authKey = RemoteP2pCrypto.deriveAuthKey(pairKey, room)
            val probeKey = RemoteP2pCrypto.deriveProbeKey(authKey, room)
            val oldProbe = JSONObject()
                .put("v", RemoteP2p.VERSION)
                .put("t", "probe")
                .put("n", "0123456789abcdef0123456789abcdef")
                .toString().toByteArray(Charsets.UTF_8)
            val sealed = RemoteP2pCrypto.seal(probeKey, room, "p2d", oldProbe)
            val packet = ByteArray(sealed.size + 1)
            packet[0] = 'P'.code.toByte()
            System.arraycopy(sealed, 0, packet, 1, sealed.size)
            attacker.send(java.net.DatagramPacket(packet, packet.size, java.net.InetSocketAddress("127.0.0.1", device.localPort)))
            Thread.sleep(700)
            assertFalse(device.isConnected)
        } finally {
            attacker.close()
            device.close()
        }
    }

    @Test
    fun parentClientCompletesOfferAnswerAndSendsOverUdp() {
        val linkKey = ByteArray(32) { i -> (i + 11).toByte() }
        val room = "feedfacecafebeef0123456789abcdef"
        val requestLatch = CountDownLatch(1)
        val responseLatch = CountDownLatch(1)
        val receivedRequest = AtomicReference<ByteArray>()
        val receivedResponse = AtomicReference<JSONObject>()
        val clientRef = AtomicReference<ParentP2pClient>()
        lateinit var device: RemoteP2p
        device = RemoteP2p(
            RemoteP2p.ROLE_DEVICE, linkKey, room,
            onMessage = { bytes ->
                receivedRequest.set(bytes)
                requestLatch.countDown()
                device.sendMessage(
                    JSONObject().put("k", "res").put("id", "req-1").put("s", 200)
                        .put("b", "").toString().toByteArray(Charsets.UTF_8),
                    3000
                )
            },
            stunServers = emptyList(),
            socket = DatagramSocket(InetSocketAddress("127.0.0.1", 0))
        )
        val client = ParentP2pClient(
            pairKey = linkKey,
            roomId = room,
            sendInner = { obj ->
                if (obj.optString("k") != "p2p") {
                    false
                } else {
                    val answer = JSONObject()
                        .put("k", "p2p_ans")
                        .put("id", obj.optString("id"))
                        .put("v", RemoteP2p.VERSION)
                        .put("c", RemoteP2p.candidatesToJson(device.gatherCandidates()))
                    clientRef.get().onAnswer(answer)
                    device.startPunch(RemoteP2p.parseCandidates(obj.optJSONArray("c")))
                    true
                }
            },
            onResponse = { obj -> receivedResponse.set(obj); responseLatch.countDown() },
            onEnded = { },
            stunServers = emptyList(),
            socketFactory = { DatagramSocket(InetSocketAddress("127.0.0.1", 0)) }
        )
        clientRef.set(client)
        try {
            client.start()
            assertTrue(waitUntil(5000) { client.isReady() })

            val request = "{\"k\":\"req\",\"id\":\"req-1\",\"p\":\"/api/status\"}".toByteArray(Charsets.UTF_8)
            assertEquals(ParentP2pClient.SendOutcome.SENT, client.trySendRequest(request, 3000))
            assertTrue(requestLatch.await(3, TimeUnit.SECONDS))
            assertArrayEquals(request, receivedRequest.get()!!)
            assertTrue(responseLatch.await(3, TimeUnit.SECONDS))
            assertEquals("res", receivedResponse.get()!!.optString("k"))
            assertEquals(200, receivedResponse.get()!!.optInt("s"))
        } finally {
            client.close()
            device.close()
        }
    }

    private fun buildStun(tx: ByteArray, attrType: Int): ByteArray {
        val packet = ByteArray(32)
        packet[0] = 0x01
        packet[1] = 0x01
        packet[2] = 0x00
        packet[3] = 0x0C
        packet[4] = 0x21
        packet[5] = 0x12
        packet[6] = 0xA4.toByte()
        packet[7] = 0x42
        System.arraycopy(tx, 0, packet, 8, 12)
        packet[20] = ((attrType ushr 8) and 0xFF).toByte()
        packet[21] = (attrType and 0xFF).toByte()
        packet[22] = 0x00
        packet[23] = 0x08
        packet[24] = 0x00
        packet[25] = 0x01
        val xorPort = 45678 xor 0x2112
        packet[26] = ((xorPort ushr 8) and 0xFF).toByte()
        packet[27] = (xorPort and 0xFF).toByte()
        val ip = intArrayOf(203, 0, 113, 9)
        val magic = intArrayOf(0x21, 0x12, 0xA4, 0x42)
        for (i in 0 until 4) {
            val mask = if (attrType == 0x0020) magic[i] else 0
            packet[28 + i] = ((ip[i] xor mask) and 0xFF).toByte()
        }
        return packet
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(20)
        }
        return condition()
    }

    private fun hex(bytes: ByteArray): String {
        val digits = "0123456789abcdef"
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(digits[v ushr 4])
            sb.append(digits[v and 0x0F])
        }
        return sb.toString()
    }
}
