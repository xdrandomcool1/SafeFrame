//! Zero-copy IPv4/UDP DNS tunnel packet parser, RFC 1071 checksum, and packet builder.
//! Exact semantic match to `DnsPacket` in `DnsPacketParser.kt`.

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ParsedUdp {
    pub src_ip: i32,
    pub dst_ip: i32,
    pub src_port: i32,
    pub dst_port: i32,
    pub payload_offset: i32,
    pub payload_length: i32,
}

#[inline(always)]
fn u16_be(b: &[u8], i: usize) -> usize {
    ((b[i] as usize) << 8) | (b[i + 1] as usize)
}

#[inline(always)]
fn i32_be(b: &[u8], i: usize) -> i32 {
    i32::from_be_bytes([b[i], b[i + 1], b[i + 2], b[i + 3]])
}

#[inline(always)]
fn put16_be(b: &mut [u8], i: usize, v: u16) {
    let bytes = v.to_be_bytes();
    b[i] = bytes[0];
    b[i + 1] = bytes[1];
}

#[inline(always)]
fn put32_be(b: &mut [u8], i: usize, v: i32) {
    let bytes = v.to_be_bytes();
    b[i..i + 4].copy_from_slice(&bytes);
}

/// RFC 1071 one's complement IPv4 header checksum.
pub fn checksum(b: &[u8], off: usize, len: usize) -> u16 {
    if off.saturating_add(len) > b.len() {
        return 0;
    }
    let slice = &b[off..off + len];
    let mut sum: u32 = 0;
    let mut i = 0usize;
    while i + 1 < slice.len() {
        sum += ((slice[i] as u32) << 8) | (slice[i + 1] as u32);
        i += 2;
    }
    if i < slice.len() {
        sum += (slice[i] as u32) << 8;
    }
    while (sum >> 16) != 0 {
        sum = (sum & 0xFFFF) + (sum >> 16);
    }
    (!sum & 0xFFFF) as u16
}

/// Parses an unfragmented IPv4 UDP datagram.
pub fn parse_udp(packet: &[u8], length: usize) -> Option<ParsedUdp> {
    let len = length.min(packet.len());
    if len < 28 {
        return None;
    }
    let version = (packet[0] >> 4) & 0xF;
    if version != 4 {
        return None;
    }
    let ihl = ((packet[0] & 0xF) as usize) * 4;
    if ihl < 20 || len < ihl + 8 {
        return None;
    }
    let total = u16_be(packet, 2);
    if total > len || total < ihl + 8 {
        return None;
    }
    if packet[9] != 17 {
        return None;
    }
    let fragment = u16_be(packet, 6);
    if (fragment & 0x3FFF) != 0 {
        return None;
    }
    let udp_len = u16_be(packet, ihl + 4);
    if udp_len < 8 || ihl + udp_len > total {
        return None;
    }
    Some(ParsedUdp {
        src_ip: i32_be(packet, 12),
        dst_ip: i32_be(packet, 16),
        src_port: u16_be(packet, ihl) as i32,
        dst_port: u16_be(packet, ihl + 2) as i32,
        payload_offset: (ihl + 8) as i32,
        payload_length: (udp_len - 8) as i32,
    })
}

/// Writes an IPv4/UDP datagram into `out` and returns total byte length, or `None` on overflow.
#[allow(clippy::too_many_arguments)]
pub fn build_udp(
    out: &mut [u8],
    src_ip: i32,
    src_port: i32,
    dst_ip: i32,
    dst_port: i32,
    payload: &[u8],
    payload_len: usize,
    id: i32,
) -> Option<usize> {
    if payload_len > payload.len() {
        return None;
    }
    let total = 28usize.checked_add(payload_len)?;
    if total > out.len() || total > 0xFFFF {
        return None;
    }
    out[0] = 0x45;
    out[1] = 0;
    put16_be(out, 2, total as u16);
    put16_be(out, 4, (id & 0xFFFF) as u16);
    put16_be(out, 6, 0x4000);
    out[8] = 64;
    out[9] = 17;
    put16_be(out, 10, 0);
    put32_be(out, 12, src_ip);
    put32_be(out, 16, dst_ip);
    let csum = checksum(out, 0, 20);
    put16_be(out, 10, csum);
    put16_be(out, 20, (src_port & 0xFFFF) as u16);
    put16_be(out, 22, (dst_port & 0xFFFF) as u16);
    put16_be(out, 24, (8 + payload_len) as u16);
    put16_be(out, 26, 0);
    out[28..total].copy_from_slice(&payload[..payload_len]);
    Some(total)
}
