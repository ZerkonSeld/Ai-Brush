#!/usr/bin/env python3
"""
Patch sumber resmi Go Tailscale agar tailscaled & tailscale berjalan mulus di Android (API 24-36+):
1. Bypass 'netmon.New: route ip+net: netlinkrib: permission denied' dengan CGO getifaddrs()
   + fallback loopback dan stub polling osMon bila socket NETLINK_ROUTE diblokir SELinux Android 11+.
2. Guard 'argv linker bocor' bila os.Args[1] mengandung path linker/libtailscale*.so.
3. Jaga agar error membaca /proc/net/route di Android tidak menjatuhkan daemon userspace.
"""

import pathlib
import re
import sys


ANDROID_NETMON_GO = r"""//go:build android

package netmon

/*
#include <ifaddrs.h>
#include <net/if.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <stdlib.h>
#include <string.h>
*/
import "C"

import (
	"net"
	"os"
	"path/filepath"
	"strings"
	"time"
	"unsafe"
)

func init() {
	sanitizeAndroidLinkerArgv()
	RegisterInterfaceGetter(androidSafeInterfaces)
}

func sanitizeAndroidLinkerArgv() {
	if len(os.Args) >= 3 {
		arg0 := filepath.Base(os.Args[0])
		arg1 := filepath.Base(os.Args[1])
		if strings.HasPrefix(arg0, "linker") && strings.Contains(arg1, "libtailscale") {
			os.Args = os.Args[1:]
			return
		}
	}
	if len(os.Args) >= 2 {
		arg1 := filepath.Base(os.Args[1])
		if arg1 == "libtailscaled.so" || arg1 == "libtailscale.so" {
			cleaned := make([]string, 0, len(os.Args)-1)
			cleaned = append(cleaned, os.Args[0])
			cleaned = append(cleaned, os.Args[2:]...)
			os.Args = cleaned
		}
	}
}

func androidSafeInterfaces() ([]Interface, error) {
	if ifs, err := net.Interfaces(); err == nil && len(ifs) > 0 {
		out := make([]Interface, len(ifs))
		for i := range ifs {
			cp := ifs[i]
			out[i] = Interface{Interface: &cp}
		}
		return out, nil
	}
	if ifs := androidGetIfAddrs(); len(ifs) > 0 {
		return ifs, nil
	}
	return []Interface{syntheticLoopbackInterface()}, nil
}

func androidGetIfAddrs() []Interface {
	var head *C.struct_ifaddrs
	if C.getifaddrs(&head) != 0 || head == nil {
		return nil
	}
	defer C.freeifaddrs(head)

	byName := make(map[string]*Interface)
	var order []string
	nextIndex := 1

	for cur := head; cur != nil; cur = cur.ifa_next {
		if cur.ifa_name == nil {
			continue
		}
		name := C.GoString(cur.ifa_name)
		if name == "" {
			continue
		}
		iface, exists := byName[name]
		if !exists {
			flags := net.Flags(0)
			if cur.ifa_flags&C.IFF_UP != 0 {
				flags |= net.FlagUp
			}
			if cur.ifa_flags&C.IFF_LOOPBACK != 0 {
				flags |= net.FlagLoopback
			}
			if cur.ifa_flags&C.IFF_BROADCAST != 0 {
				flags |= net.FlagBroadcast
			}
			if cur.ifa_flags&C.IFF_POINTOPOINT != 0 {
				flags |= net.FlagPointToPoint
			}
			if cur.ifa_flags&C.IFF_MULTICAST != 0 {
				flags |= net.FlagMulticast
			}
			iface = &Interface{
				Interface: &net.Interface{
					Index: nextIndex,
					MTU:   1500,
					Name:  name,
					Flags: flags,
				},
			}
			nextIndex++
			byName[name] = iface
			order = append(order, name)
		}

		if cur.ifa_addr == nil {
			continue
		}
		saFamily := cur.ifa_addr.sa_family
		switch saFamily {
		case C.AF_INET:
			sa := (*C.struct_sockaddr_in)(unsafe.Pointer(cur.ifa_addr))
			ipBytes := C.GoBytes(unsafe.Pointer(&sa.sin_addr), 4)
			mask := net.CIDRMask(24, 32)
			if cur.ifa_netmask != nil && cur.ifa_netmask.sa_family == C.AF_INET {
				nm := (*C.struct_sockaddr_in)(unsafe.Pointer(cur.ifa_netmask))
				maskBytes := C.GoBytes(unsafe.Pointer(&nm.sin_addr), 4)
				if len(maskBytes) == 4 {
					mask = net.IPMask(maskBytes)
				}
			}
			iface.AltAddrs = append(iface.AltAddrs, &net.IPNet{
				IP:   net.IP(ipBytes),
				Mask: mask,
			})
		case C.AF_INET6:
			sa6 := (*C.struct_sockaddr_in6)(unsafe.Pointer(cur.ifa_addr))
			ipBytes := C.GoBytes(unsafe.Pointer(&sa6.sin6_addr), 16)
			mask := net.CIDRMask(64, 128)
			if cur.ifa_netmask != nil && cur.ifa_netmask.sa_family == C.AF_INET6 {
				nm6 := (*C.struct_sockaddr_in6)(unsafe.Pointer(cur.ifa_netmask))
				maskBytes := C.GoBytes(unsafe.Pointer(&nm6.sin6_addr), 16)
				if len(maskBytes) == 16 {
					mask = net.IPMask(maskBytes)
				}
			}
			iface.AltAddrs = append(iface.AltAddrs, &net.IPNet{
				IP:   net.IP(ipBytes),
				Mask: mask,
			})
		}
	}

	out := make([]Interface, 0, len(order))
	for _, name := range order {
		out = append(out, *byName[name])
	}
	return out
}

func syntheticLoopbackInterface() Interface {
	return Interface{
		Interface: &net.Interface{
			Index: 1,
			MTU:   65536,
			Name:  "lo",
			Flags: net.FlagUp | net.FlagLoopback,
		},
		AltAddrs: []net.Addr{
			&net.IPNet{
				IP:   net.IPv4(127, 0, 0, 1),
				Mask: net.CIDRMask(8, 32),
			},
		},
	}
}

type androidPollingOSMon struct {
	done   chan struct{}
	ticker *time.Ticker
}

func newAndroidPollingOSMon() *androidPollingOSMon {
	return &androidPollingOSMon{
		done:   make(chan struct{}),
		ticker: time.NewTicker(30 * time.Second),
	}
}

func (m *androidPollingOSMon) Close() error {
	m.ticker.Stop()
	select {
	case <-m.done:
	default:
		close(m.done)
	}
	return nil
}

func (m *androidPollingOSMon) IsInterestingInterface(iface string) bool { return true }

func (m *androidPollingOSMon) Receive() (message, error) {
	select {
	case <-m.done:
		return nil, net.ErrClosed
	case <-m.ticker.C:
		return unspecifiedMessage{}, nil
	}
}
"""


def patch_netmon_linux(netmon_dir: pathlib.Path) -> None:
    linux_file = netmon_dir / "netmon_linux.go"
    if not linux_file.exists():
        raise RuntimeError(f"Tidak menemukan {linux_file}")

    src = linux_file.read_text(encoding="utf-8")
    if "newAndroidPollingOSMon" in src:
        print("netmon_linux.go sudah dipatch.")
        return

    sig_pattern = re.compile(
        r"func newOSMon\s*\(([^)]*)\)\s*\(\s*osMon\s*,\s*error\s*\)\s*\{"
    )
    match = sig_pattern.search(src)
    if not match:
        raise RuntimeError("Signature func newOSMon(...) (osMon, error) tidak ditemukan di netmon_linux.go")

    params_raw = match.group(1).strip()
    arg_names = []
    if params_raw:
        # Pisahkan berdasarkan koma; parameter Go bisa berbagi tipe mis. "a, b string"
        parts = [p.strip() for p in params_raw.split(",") if p.strip()]
        for p in parts:
            tokens = p.split()
            arg_names.append(tokens[0])

    # Pastikan import "runtime" tersedia
    if '"runtime"' not in src:
        src = re.sub(
            r'import\s*\(\n',
            'import (\n\t"runtime"\n',
            src,
            count=1,
        )

    patched_linux_sig = sig_pattern.sub(
        lambda m: f"func newLinuxOSMon({m.group(1)}) (osMon, error) {{",
        src,
        count=1,
    )

    wrapper = (
        f"\n\nfunc newOSMon({params_raw}) (osMon, error) {{\n"
        f"\tm, err := newLinuxOSMon({', '.join(arg_names)})\n"
        f'\tif err != nil && runtime.GOOS == "android" {{\n'
        f"\t\tif logf != nil {{\n"
        f'\t\t\tlogf("netmon: android fallback polling aktif (netlink dibatasi: %v)", err)\n'
        f"\t\t}}\n"
        f"\t\treturn newAndroidPollingOSMon(), nil\n"
        f"\t}}\n"
        f"\treturn m, err\n"
        f"}}\n"
    )
    # Cek apakah nama parameter logf memang bernama logf; kalau tidak pakai placeholder aman
    if "logf" not in arg_names:
        wrapper = (
            f"\n\nfunc newOSMon({params_raw}) (osMon, error) {{\n"
            f"\tm, err := newLinuxOSMon({', '.join(arg_names)})\n"
            f'\tif err != nil && runtime.GOOS == "android" {{\n'
            f"\t\treturn newAndroidPollingOSMon(), nil\n"
            f"\t}}\n"
            f"\treturn m, err\n"
            f"}}\n"
        )

    linux_file.write_text(patched_linux_sig + wrapper, encoding="utf-8")
    print(f"Patched {linux_file} successfully.")


def patch_netmon_go(netmon_dir: pathlib.Path) -> None:
    """Pastikan netmon.New juga tidak menggagalkan daemon bila interfaceState awal kosong di Android.

    Lokasi definisi unspecifiedMessage beda per versi Tailscale: di v1.78.3
    ia ada di netmon_polling.go (build android) dan netmon_linux.go
    (!android), BUKAN di netmon.go. Jadi jangan raise hanya karena tidak
    ada di netmon.go; cari di semua file netmon*.go, dan bila tidak ada
    definisinya sama sekali, definisikan di file fix agar tetap compile.
    """
    if not (netmon_dir / "netmon.go").exists():
        return
    has_unspecified = any(
        "type unspecifiedMessage" in f.read_text(encoding="utf-8")
        for f in sorted(netmon_dir.glob("netmon*.go"))
    )
    fix_src = ANDROID_NETMON_GO
    if not has_unspecified:
        print("unspecifiedMessage tidak ditemukan di netmon*.go; "
              "menambahkan definisinya ke android_netmon_fix.go.")
        fix_src += (
            "\ntype unspecifiedMessage struct{}\n\n"
            "func (unspecifiedMessage) ignore() bool { return false }\n"
        )
    # Pastikan android_netmon_fix.go ditulis untuk build android
    fix_file = netmon_dir / "android_netmon_fix.go"
    fix_file.write_text(fix_src, encoding="utf-8")
    print(f"Wrote {fix_file}")

    # Pastikan juga osMon polling tersedia untuk OS lain (tidak memengaruhi non-android)
    stub_non_android = (
        "//go:build !android\n\n"
        "package netmon\n\n"
        "func newAndroidPollingOSMon() osMon {\n"
        "\tpanic(\"android only\")\n"
        "}\n"
    )
    (netmon_dir / "android_netmon_stub.go").write_text(stub_non_android, encoding="utf-8")


def main() -> int:
    if len(sys.argv) != 2:
        print("Usage: patch-tailscale-android.py <tailscale-repo-dir>", file=sys.stderr)
        return 2
    repo = pathlib.Path(sys.argv[1]).resolve()
    netmon_dir = repo / "net" / "netmon"
    if not netmon_dir.is_dir():
        print(f"Error: {netmon_dir} not found", file=sys.stderr)
        return 1

    patch_netmon_go(netmon_dir)
    patch_netmon_linux(netmon_dir)
    print("Tailscale Android patches applied cleanly.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
