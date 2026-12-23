/* Linux launcher for the vendored HEV: argv[1] = YAML config file. */
#include <stdio.h>
#include "hev-main.h"

int main(int argc, char **argv) {
    static char text[8192];
    FILE *f = argc > 1 ? fopen(argv[1], "r") : NULL;
    if (!f) return 2;
    size_t n = fread(text, 1, sizeof text - 1, f);
    fclose(f);
    return hev_socks5_tunnel_main_from_str((unsigned char *)text, n, -1);
}
