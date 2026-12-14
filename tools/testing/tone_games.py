"""Writes tiny programs that play a constant tone, for checking sound without a real game."""
import pathlib, struct, sys


def arm(writes):
    """ARM code that stores each (address, value, size) and then stops."""
    code, literals, total = [], [], len(writes) * 3 + 1
    for address, value, size in writes:
        for register, number in ((0, address), (1, value)):
            offset = (total + len(literals) - len(code) - 2) * 4
            literals.append(number)
            code.append(0xe59f0000 | register << 12 | offset)
        code.append({4: 0xe5801000, 2: 0xe1c010b0}[size])
    code.append(0xeafffffe)
    return struct.pack(f'<{len(code) + len(literals)}I', *code, *literals)


def nes():
    code = bytes([0x78, 0xd8])
    for address, value in ((0x4017, 0x40), (0x4015, 1), (0x4000, 0xbf), (0x4001, 0), (0x4002, 0xfd), (0x4003, 0)):
        code += bytes([0xa9, value, 0x8d]) + struct.pack('<H', address)
    code += bytes([0x4c]) + struct.pack('<H', 0xc000 + len(code))
    program = bytearray(16384)
    program[:len(code)] = code
    program[0x3ffa:] = struct.pack('<3H', 0xc000, 0xc000, 0xc000)
    return b'NES\x1a\x01\x01' + bytes(10) + program + bytes(8192)


def snes():
    """Uploads a looping square sample and a player to the sound chip."""
    player = b''
    for register, value in ((0x6c, 0x20), (0x5c, 0), (0x5d, 3), (0x0c, 0x7f), (0x1c, 0x7f), (0x2c, 0), (0x3c, 0),
                            (0x4d, 0), (0x3d, 0), (0x2d, 0), (0, 0x7f), (1, 0x7f), (2, 0), (3, 0x10), (4, 0),
                            (5, 0), (7, 0x7f), (0x4c, 1)):
        player += bytes([0x8f, register, 0xf2, 0x8f, value, 0xf3])
    image = bytearray(0x130)
    image[:len(player) + 2] = player + b'\x2f\xfe'
    struct.pack_into('<2H', image, 0x100, 0x310, 0x310)
    image[0x110:0x119] = bytes([0xb3] + [0x77] * 4 + [0x99] * 4)
    code = bytes.fromhex(
        '78 18 fb c2 10 e2 20 a2 aa bb ec 40 21 d0 fb a9 01 8d 41 21 a2 00 02 8e 42 21 a9 cc 8d 40 21 cd 40 21 d0 fb'
        'a2 00 00 bd 00 90 8d 41 21 8a 8d 40 21 cd 40 21 d0 fb e8 e0 30 01 d0 eb'
        'a0 00 02 8c 42 21 a9 00 8d 41 21 8a 1a 8d 40 21 80 fe')
    rom = bytearray(32768)
    rom[:len(code)] = code
    rom[0x1000:0x1130] = image
    rom[0x7fc0:0x7fd5] = b'TONE'.ljust(21)
    rom[0x7fd5:0x7fdc] = bytes([0x20, 0, 5, 0, 1, 0, 0])
    struct.pack_into('<H', rom, 0x7ffc, 0x8000)
    struct.pack_into('<2H', rom, 0x7fdc, 0xffff, 0)
    total = sum(rom) & 0xffff
    struct.pack_into('<2H', rom, 0x7fdc, total ^ 0xffff, total)
    return rom


def gba():
    rom = bytearray(65536)
    struct.pack_into('<I', rom, 0, 0xea00002e)
    rom[0xa0:0xa4], rom[0xb2] = b'TONE', 0x96
    body = arm([(0x4000084, 0x80, 2), (0x4000080, 0x1177, 2), (0x4000082, 2, 2), (0x4000060, 0, 2),
                (0x4000062, 0xf080, 2), (0x4000064, 0x8700, 2)])
    rom[0xc0:0xc0 + len(body)] = body
    rom[0xbd] = (-sum(rom[0xa0:0xbd]) - 0x19) & 255
    return rom


def ds():
    def padded(data): return data + bytes(-len(data) % 0x200)
    arm9 = padded(arm([(0x4000304, 0x8003, 2), (0x4000000, 0x10000, 4), (0x5000000, 0x03e0, 2)]))
    arm7 = padded(arm([(0x4000304, 1, 2), (0x4000504, 0x200, 2), (0x4000500, 0x807f, 2),
                       (0x4000488, -0x4a5 & 0xffff, 2), (0x4000480, 0xe340007f, 4)]))
    header = bytearray(0x200)
    header[0:4], header[0xc:0x10] = b'TONE', b'####'
    second = 0x4000 + len(arm9)
    struct.pack_into('<4I', header, 0x20, 0x4000, 0x2000000, 0x2000000, len(arm9))
    struct.pack_into('<4I', header, 0x30, second, 0x2380000, 0x2380000, len(arm7))
    struct.pack_into('<2I', header, 0x80, second + len(arm7), 0x4000)
    crc = 0xffff
    for value in header[:0x15e]:
        crc ^= value
        for _ in range(8):
            crc = crc >> 1 ^ 0xa001 if crc & 1 else crc >> 1
    struct.pack_into('<H', header, 0x15e, crc)
    return (bytes(header) + bytes(0x3e00) + arm9 + arm7).ljust(131072, b'\0')


def genesis():
    rom = bytearray(65536)
    struct.pack_into('>2I', rom, 0, 0xfffe00, 0x200)
    for vector in range(2, 64):
        struct.pack_into('>I', rom, vector * 4, 0x200)
    rom[0x100:0x110], rom[0x1f0:0x1f3] = b'SEGA MEGA DRIVE ', b'JUE'
    struct.pack_into('>2I', rom, 0x1a0, 0, 65535)
    code = b'\x23\xfcSEGA' + struct.pack('>I', 0xa14000)
    for value in (0x8e, 0x0f, 0x90):
        code += struct.pack('>HHI', 0x13fc, value, 0xc00011)
    code += b'\x60\xfe'
    rom[0x200:0x200 + len(code)] = code
    return rom


if __name__ == '__main__':
    folder = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else 'tones')
    folder.mkdir(parents=True, exist_ok=True)
    for name, build in (('tone.nes', nes), ('tone.sfc', snes), ('tone.gba', gba), ('tone.nds', ds), ('tone.md', genesis)):
        (folder / name).write_bytes(build())
        print(folder / name)
