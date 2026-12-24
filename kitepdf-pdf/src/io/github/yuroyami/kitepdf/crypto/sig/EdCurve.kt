package io.github.yuroyami.kitepdf.crypto.sig

import io.github.yuroyami.kitepdf.crypto.Sha3
import io.github.yuroyami.kitepdf.crypto.Sha512

/**
 * Ed25519 and Ed448 (RFC 8032), the Edwards curve signatures that ISO/TS 32002 adds to PDF. The
 * curve is `a x^2 + y^2 = 1 + d x^2 y^2` modulo [p], [l] the order of its base point. It only
 * checks signatures, whose numbers are all public, so nothing here hides its timing.
 */
internal class EdCurve private constructor(
    private val p: BigNat,
    private val a: BigNat,
    private val d: BigNat,
    private val l: BigNat,
    baseX: BigNat,
    baseY: BigNat,
    /** The bytes of an encoded point, and of each half of a signature. */
    private val size: Int,
    /** The hash of RFC 8032 over the two points and the message, before its reduction modulo [l]. */
    private val challenge: (ByteArray) -> ByteArray,
) {
    /** A point as X/Z and Y/Z, so that adding takes no inversion. */
    private class Point(val x: BigNat, val y: BigNat, val z: BigNat)

    private val base = Point(baseX, baseY, BigNat.ONE)

    /** Whether [signature] signs [message] under the encoded [key]: `S B = R + k A` (RFC 8032, 5.1.7 and 5.2.7). */
    fun verify(key: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (signature.size != 2 * size) return false
        val r = signature.copyOfRange(0, size)
        val s = littleEndian(signature.copyOfRange(size, 2 * size))
        if (s >= l) return false
        val keyPoint = decode(key) ?: return false
        val rPoint = decode(r) ?: return false
        val k = littleEndian(challenge(r + key + message)) % l
        val left = times(base, s)
        val right = add(rPoint, times(keyPoint, k))
        return mul(left.x, right.z) == mul(right.x, left.z) && mul(left.y, right.z) == mul(right.y, left.z)
    }

    /** RFC 8032, 5.1.3 and 5.2.3: y in little-endian order with the lowest bit of x on top; null when no point has it. */
    private fun decode(bytes: ByteArray): Point? {
        if (bytes.size != size) return null
        val odd = bytes[size - 1].toInt() and 0x80 != 0
        val y = littleEndian(bytes.copyOf().also { it[size - 1] = (it[size - 1].toInt() and 0x7F).toByte() })
        if (y >= p) return null
        val ySquared = mul(y, y)
        val x = root(mul(sub(ySquared, BigNat.ONE), inverse(sub(mul(d, ySquared), a)))) ?: return null
        if (x.isZero) return if (odd) null else Point(x, y, BigNat.ONE)
        return Point(if (x.testBit(0) == odd) x else p - x, y, BigNat.ONE)
    }

    /** A square root of [square] modulo [p], or null when it has none. */
    private fun root(square: BigNat): BigNat? {
        if (p.testBit(1)) { // p is 3 modulo 4, as for Ed448, or 5 modulo 8, as for Ed25519
            val x = square.modPow((p + BigNat.ONE).divRem(BigNat.of(4)).first, p)
            return x.takeIf { mul(it, it) == square }
        }
        val x = square.modPow((p + BigNat.of(3)).divRem(BigNat.of(8)).first, p)
        if (mul(x, x) == square) return x
        val turned = mul(x, BigNat.of(2).modPow((p - BigNat.ONE).divRem(BigNat.of(4)).first, p))
        return turned.takeIf { mul(it, it) == square }
    }

    private fun times(point: Point, by: BigNat): Point {
        var out = Point(BigNat.ZERO, BigNat.ONE, BigNat.ONE)
        for (i in by.bitLength - 1 downTo 0) {
            out = add(out, out)
            if (by.testBit(i)) out = add(out, point)
        }
        return out
    }

    /** The projective addition of twisted Edwards curves, which on these two curves holds for equal and neutral points too. */
    private fun add(m: Point, n: Point): Point {
        val z = mul(m.z, n.z)
        val zz = mul(z, z)
        val x = mul(m.x, n.x)
        val y = mul(m.y, n.y)
        val e = mul(d, mul(x, y))
        val f = sub(zz, e)
        val g = (zz + e) % p
        val cross = sub(sub(mul((m.x + m.y) % p, (n.x + n.y) % p), x), y)
        return Point(mul(mul(z, f), cross), mul(mul(z, g), sub(y, mul(a, x))), mul(f, g))
    }

    private fun mul(m: BigNat, n: BigNat): BigNat = (m * n) % p

    /** [m] minus [n], both below [p]. */
    private fun sub(m: BigNat, n: BigNat): BigNat = if (m >= n) m - n else m + p - n

    private fun inverse(m: BigNat): BigNat = m.modPow(p - BigNat.of(2), p)

    private fun littleEndian(bytes: ByteArray): BigNat = BigNat.fromBytes(bytes.reversedArray())

    companion object {
        /** The curve that the algorithm [oid] of RFC 8410 names, or null for another algorithm. */
        fun byOid(oid: String?): EdCurve? = when (oid) {
            ED25519 -> ed25519
            ED448 -> ed448
            else -> null
        }

        private const val ED25519 = "1.3.101.112"
        private const val ED448 = "1.3.101.113"

        /** RFC 8032, 5.1. */
        private val ed25519: EdCurve by lazy {
            val p = BigNat.ONE.shl(255) - BigNat.of(19)
            EdCurve(
                p = p,
                a = p - BigNat.ONE,
                d = BigNat.fromHex("52036cee2b6ffe738cc740797779e89800700a4d4141d8ab75eb4dca135978a3"),
                l = BigNat.fromHex("1000000000000000000000000000000014def9dea2f79cd65812631a5cf5d3ed"),
                baseX = BigNat.fromHex("216936d3cd6e53fec0a4e231fdd6dc5c692cc7609525a7b2c9562d608f25d51a"),
                baseY = BigNat.fromHex("6666666666666666666666666666666666666666666666666666666666666658"),
                size = 32,
                challenge = Sha512::hash,
            )
        }

        /** RFC 8032, 5.2, whose hash starts with `dom4` for no context. */
        private val ed448: EdCurve by lazy {
            val p = BigNat.ONE.shl(448) - BigNat.ONE.shl(224) - BigNat.ONE
            val dom4 = "SigEd448".encodeToByteArray() + byteArrayOf(0, 0)
            EdCurve(
                p = p,
                a = BigNat.ONE,
                d = p - BigNat.of(39081),
                l = BigNat.fromHex("3fffffffffffffffffffffffffffffffffffffffffffffffffffffff7cca23e9c44edb49aed63690216cc2728dc58f552378c292ab5844f3"),
                baseX = BigNat.fromHex("4f1970c66bed0ded221d15a622bf36da9e146570470f1767ea6de324a3d3a46412ae1af72ab66511433b80e18b00938e2626a82bc70cc05e"),
                baseY = BigNat.fromHex("693f46716eb6bc248876203756c9c7624bea73736ca3984087789c1e05a0c2d73ad3ff1ce67c39c4fdbd132c4ed7c8ad9808795bf230fa14"),
                size = 57,
                challenge = { Sha3.shake256(dom4 + it, 114) },
            )
        }
    }
}
