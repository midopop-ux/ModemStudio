/*
 * Modem Studio — Standalone Native QMI Engine (ARM64 Android / Bionic)
 *
 * Communicates directly with Qualcomm modem services over Linux AF_QIPCRTR (42):
 *   - QMI_DMS (service 0x02): Read-only hardware RF band capabilities.
 *   - QMI_NAS (service 0x03): Read-only system selection, EN-DC, active RF/CA,
 *     and live signal strength diagnostics.
 *   - QMI_PDC (service 0x24): Read-only active/list/info queries, plus safe
 *     SET_SELECTED_CONFIG (0x0023) & ACTIVATE_CONFIG (0x0027) for preloaded
 *     signed MBNs only.
 *
 * Safety invariants:
 *   - Never emits QMI_PDC RESET (0x0000), DELETE_CONFIG (0x0025),
 *     LOAD_CONFIG (0x0026), or DEACTIVATE_CONFIG (0x002B).
 *   - Outputs structured JSON on stdout for every command and error path.
 */

#define _POSIX_C_SOURCE 200809L

#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <limits.h>
#include <poll.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

/* ---- AF_QIPCRTR & QMI protocol constants ---- */

#ifndef AF_QIPCRTR
#define AF_QIPCRTR 42
#endif

#define QRTR_PORT_CTRL        0xFFFFFFFEU
#define QRTR_TYPE_NEW_SERVER  4U
#define QRTR_TYPE_NEW_LOOKUP  10U

#define QMI_SVC_DMS           0x0002U
#define QMI_SVC_NAS           0x0003U
#define QMI_SVC_PDC           0x0024U

#define QMI_FLAG_REQUEST      0x00U
#define QMI_FLAG_RESPONSE     0x02U
#define QMI_FLAG_INDICATION   0x04U
#define QMI_HDR_LEN           7U

/* QMI_DMS message IDs (read-only) */
#define DMS_GET_BAND_CAPABILITY  0x0045U

/* QMI_PDC message IDs (safe subset only) */
#define PDC_GET_SELECTED_CONFIG  0x0022U
#define PDC_SET_SELECTED_CONFIG  0x0023U
#define PDC_LIST_CONFIGS         0x0024U
#define PDC_ACTIVATE_CONFIG      0x0027U
#define PDC_GET_CONFIG_INFO      0x0028U

/* QMI_NAS message IDs (read-only subset) */
#define NAS_GET_RF_BAND_INFO     0x0031U
#define NAS_GET_SYS_SEL_PREF     0x0034U
#define NAS_BIND_SUBSCRIPTION    0x0045U
#define NAS_GET_SIG_INFO         0x004FU
#define NAS_GET_LTE_CPHY_CA_INFO 0x00ACU
#define NAS_GET_ENDC_CONFIG      0x00E8U

#define PDC_CONFIG_TYPE_SW       1U
#define PDC_ACTIVATION_REGULAR   0U
#define PDC_LIST_IND_TOKEN       777U

#define MAX_QMI_PKT              65536U
#define MAX_TLV_ENTRIES          64U
#define MAX_CONFIG_ID_LEN        124U
#define MAX_PROFILES             1024U
#define MAX_DESC_LEN             256U

struct sockaddr_qrtr {
    uint16_t sq_family;
    uint16_t sq_pad;
    uint32_t sq_node;
    uint32_t sq_port;
};

typedef struct {
    uint8_t  type;
    uint16_t len;
    const uint8_t *val;
} qmi_tlv_t;

typedef struct {
    uint8_t   buf[MAX_QMI_PKT];
    size_t    raw_len;
    qmi_tlv_t tlvs[MAX_TLV_ENTRIES];
    size_t    count;
} qmi_msg_t;

typedef struct {
    uint8_t  id[MAX_CONFIG_ID_LEN];
    uint8_t  id_len;
    uint32_t ctype;
    uint32_t version;
    uint32_t size;
    char     desc[MAX_DESC_LEN];
} pdc_profile_t;

/* ---- Little-endian & timing helpers ---- */

static uint16_t get_le16(const uint8_t *p) {
    return (uint16_t)p[0] | ((uint16_t)p[1] << 8);
}

static uint32_t get_le32(const uint8_t *p) {
    return (uint32_t)p[0] |
           ((uint32_t)p[1] << 8) |
           ((uint32_t)p[2] << 16) |
           ((uint32_t)p[3] << 24);
}

static void put_le16(uint8_t *p, uint16_t v) {
    p[0] = (uint8_t)(v & 0xFFU);
    p[1] = (uint8_t)((v >> 8) & 0xFFU);
}

static void put_le32(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)(v & 0xFFU);
    p[1] = (uint8_t)((v >> 8) & 0xFFU);
    p[2] = (uint8_t)((v >> 16) & 0xFFU);
    p[3] = (uint8_t)((v >> 24) & 0xFFU);
}

static int get_s8(uint8_t b) {
    return (b >= 0x80U) ? ((int)b - 256) : (int)b;
}

static int get_le_s16(const uint8_t *p) {
    uint16_t u = get_le16(p);
    return (u >= 0x8000U) ? ((int)u - 65536) : (int)u;
}

static uint64_t now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000ULL + (uint64_t)(ts.tv_nsec / 1000000L);
}

/* ---- JSON helpers ---- */

static void json_print_escaped(const char *s) {
    putchar('"');
    for (; *s; s++) {
        unsigned char c = (unsigned char)*s;
        switch (c) {
            case '"':  fputs("\\\"", stdout); break;
            case '\\': fputs("\\\\", stdout); break;
            case '\b': fputs("\\b", stdout);  break;
            case '\f': fputs("\\f", stdout);  break;
            case '\n': fputs("\\n", stdout);  break;
            case '\r': fputs("\\r", stdout);  break;
            case '\t': fputs("\\t", stdout);  break;
            default:
                if (c < 0x20U) {
                    printf("\\u%04x", (unsigned int)c);
                } else {
                    putchar((int)c);
                }
                break;
        }
    }
    putchar('"');
}

static void print_hex(const uint8_t *data, size_t len) {
    static const char hex[] = "0123456789abcdef";
    for (size_t i = 0; i < len; i++) {
        putchar(hex[(data[i] >> 4) & 0xFU]);
        putchar(hex[data[i] & 0xFU]);
    }
}

static const char *qmi_error_name(int err) {
    switch (err) {
        case 0x0000: return "NONE";
        case 0x0001: return "MALFORMED_MSG";
        case 0x0002: return "NO_MEMORY";
        case 0x0003: return "INTERNAL";
        case 0x0004: return "ABORTED";
        case 0x0016: return "DEVICE_IN_USE";
        case 0x0019: return "DEVICE_UNSUPPORTED";
        case 0x001A: return "NO_EFFECT";
        case 0x001E: return "NOT_PROVISIONED";
        case 0x0029: return "INVALID_ID";
        case 0x0030: return "INVALID_OPERATION";
        case 0x0031: return "INVALID_QMI_CMD";
        case 0x0046: return "NOT_FOUND";
        case 0x0052: return "INVALID_ARG";
        case 0x005A: return "INCOMPATIBLE_STATE";
        case 0x005E: return "NOT_SUPPORTED";
        default:     return "UNKNOWN";
    }
}

static void json_fail(const char *msg, const char *stage, int qmi_err, int sys_errno) {
    fputs("{\"ok\":false,\"error\":", stdout);
    json_print_escaped(msg);
    if (stage && *stage) {
        fputs(",\"stage\":", stdout);
        json_print_escaped(stage);
    }
    if (qmi_err >= 0) {
        printf(",\"qmi_error\":%d,\"qmi_error_hex\":\"0x%04x\",\"qmi_error_name\":",
               qmi_err, (unsigned int)qmi_err);
        json_print_escaped(qmi_error_name(qmi_err));
    }
    if (sys_errno > 0) {
        printf(",\"errno\":%d,\"errno_str\":", sys_errno);
        json_print_escaped(strerror(sys_errno));
    }
    fputs("}\n", stdout);
}

static int parse_hex_id(const char *hex, uint8_t *out, size_t *out_len) {
    if (!hex) return -1;
    size_t n = strlen(hex);
    if (n < 2U || (n % 2U) != 0U || (n / 2U) > MAX_CONFIG_ID_LEN) {
        return -1;
    }
    for (size_t i = 0; i < n; i++) {
        if (!isxdigit((unsigned char)hex[i])) return -1;
    }
    for (size_t i = 0; i < n / 2U; i++) {
        unsigned int byte_val = 0;
        char pair[3] = { hex[i * 2U], hex[i * 2U + 1U], '\0' };
        byte_val = (unsigned int)strtoul(pair, NULL, 16);
        out[i] = (uint8_t)byte_val;
    }
    *out_len = n / 2U;
    return 0;
}

/* ---- TLV builder & parser ---- */

static size_t tlv_append(uint8_t *buf, size_t off, size_t cap,
                         uint8_t tag, const void *val, uint16_t len) {
    if (off + 3U + len > cap) return off;
    buf[off] = tag;
    put_le16(buf + off + 1U, len);
    if (len > 0U && val) {
        memcpy(buf + off + 3U, val, len);
    }
    return off + 3U + len;
}

static size_t tlv_append_u8(uint8_t *buf, size_t off, size_t cap,
                            uint8_t tag, uint8_t v) {
    return tlv_append(buf, off, cap, tag, &v, 1U);
}

static size_t tlv_append_u32(uint8_t *buf, size_t off, size_t cap,
                             uint8_t tag, uint32_t v) {
    uint8_t le[4];
    put_le32(le, v);
    return tlv_append(buf, off, cap, tag, le, 4U);
}

static void parse_tlvs(qmi_msg_t *msg, size_t payload_len) {
    msg->count = 0;
    size_t i = 0;
    while (i + 3U <= payload_len && msg->count < MAX_TLV_ENTRIES) {
        uint8_t  tag  = msg->buf[QMI_HDR_LEN + i];
        uint16_t tlen = get_le16(msg->buf + QMI_HDR_LEN + i + 1U);
        if (i + 3U + tlen > payload_len) break;
        msg->tlvs[msg->count].type = tag;
        msg->tlvs[msg->count].len  = tlen;
        msg->tlvs[msg->count].val  = &msg->buf[QMI_HDR_LEN + i + 3U];
        msg->count++;
        i += 3U + tlen;
    }
}

static const qmi_tlv_t *find_tlv(const qmi_msg_t *msg, uint8_t tag) {
    if (!msg) return NULL;
    for (size_t i = 0; i < msg->count; i++) {
        if (msg->tlvs[i].type == tag) return &msg->tlvs[i];
    }
    return NULL;
}

static int resp_qmi_error(const qmi_msg_t *resp) {
    const qmi_tlv_t *t = find_tlv(resp, 0x02U);
    if (!t || t->len < 4U) return -1;
    uint16_t res = get_le16(t->val);
    uint16_t err = get_le16(t->val + 2U);
    return (res == 0U) ? 0 : (int)(err ? err : res);
}

static int ind_qmi_error(const qmi_msg_t *ind) {
    const qmi_tlv_t *t = find_tlv(ind, 0x01U);
    if (!t || t->len < 2U) return -1;
    return (int)get_le16(t->val);
}

/* ---- QRTR transport ---- */

static int qrtr_recv(int fd, uint32_t *src_node, uint32_t *src_port,
                     uint8_t *buf, size_t cap, int timeout_ms) {
    struct pollfd pfd;
    pfd.fd = fd;
    pfd.events = POLLIN;
    pfd.revents = 0;

    int pr;
    do {
        pr = poll(&pfd, 1, timeout_ms);
    } while (pr < 0 && errno == EINTR);

    if (pr <= 0) return 0;

    struct sockaddr_qrtr sa;
    socklen_t alen = sizeof(sa);
    ssize_t n;
    do {
        n = recvfrom(fd, buf, cap, 0, (struct sockaddr *)&sa, &alen);
    } while (n < 0 && errno == EINTR);

    if (n <= 0) return -1;
    if (src_node) *src_node = sa.sq_node;
    if (src_port) *src_port = sa.sq_port;
    return (int)n;
}

static int qrtr_open_and_lookup(uint32_t service_id, int *out_fd,
                                uint32_t *out_node, uint32_t *out_port,
                                int timeout_ms) {
    int fd = socket(AF_QIPCRTR, SOCK_DGRAM, 0);
    if (fd < 0) return -1;

    struct sockaddr_qrtr local_sa;
    memset(&local_sa, 0, sizeof(local_sa));
    local_sa.sq_family = AF_QIPCRTR;
    /*
     * Qualcomm/Android QRTR rejects explicit client bind(sq_port=0) with EINVAL
     * and instead assigns the local node up front and auto-binds an ephemeral
     * port on sendto(). Keep getsockname() authoritative here.
     */
    socklen_t slen = sizeof(local_sa);
    if (getsockname(fd, (struct sockaddr *)&local_sa, &slen) < 0) {
        int saved = errno;
        close(fd);
        errno = saved;
        return -1;
    }

    /* Send QRTR_TYPE_NEW_LOOKUP control packet (20 bytes) */
    uint8_t pkt[20];
    put_le32(pkt + 0U,  QRTR_TYPE_NEW_LOOKUP);
    put_le32(pkt + 4U,  service_id);
    put_le32(pkt + 8U,  0U);
    put_le32(pkt + 12U, 0U);
    put_le32(pkt + 16U, 0U);

    struct sockaddr_qrtr ctrl_sa;
    memset(&ctrl_sa, 0, sizeof(ctrl_sa));
    ctrl_sa.sq_family = AF_QIPCRTR;
    ctrl_sa.sq_node   = local_sa.sq_node;
    ctrl_sa.sq_port   = QRTR_PORT_CTRL;

    if (sendto(fd, pkt, sizeof(pkt), 0, (struct sockaddr *)&ctrl_sa, sizeof(ctrl_sa)) < 0) {
        int saved = errno;
        close(fd);
        errno = saved;
        return -1;
    }

    uint64_t deadline = now_ms() + (uint64_t)timeout_ms;
    uint8_t rx[512];
    while (1) {
        uint64_t now = now_ms();
        if (now >= deadline) break;
        int rem = (int)(deadline - now);
        int n = qrtr_recv(fd, NULL, NULL, rx, sizeof(rx), rem);
        if (n <= 0) break;
        if (n >= 20) {
            uint32_t cmd   = get_le32(rx + 0U);
            uint32_t svc   = get_le32(rx + 4U);
            uint32_t snode = get_le32(rx + 12U);
            uint32_t sport = get_le32(rx + 16U);
            if (cmd == QRTR_TYPE_NEW_SERVER && svc == 0U && sport == 0U) {
                break;
            }
            if (cmd == QRTR_TYPE_NEW_SERVER && svc == service_id && sport != 0U) {
                *out_fd   = fd;
                *out_node = snode;
                *out_port = sport;
                return 0;
            }
        }
    }

    close(fd);
    errno = ENOENT;
    return -1;
}

static int qmi_transact(int fd, uint32_t node, uint32_t port,
                        uint16_t txn, uint16_t msg_id,
                        const uint8_t *body, uint16_t body_len,
                        int wait_ind, int match_ind_tok, uint32_t ind_tok,
                        int timeout_ms,
                        qmi_msg_t *resp_out, int *got_resp,
                        qmi_msg_t *ind_out, int *got_ind) {
    uint8_t tx[MAX_QMI_PKT];
    if ((size_t)QMI_HDR_LEN + body_len > sizeof(tx)) {
        errno = EMSGSIZE;
        return -1;
    }

    tx[0] = QMI_FLAG_REQUEST;
    put_le16(tx + 1U, txn);
    put_le16(tx + 3U, msg_id);
    put_le16(tx + 5U, body_len);
    if (body_len > 0U && body) {
        memcpy(tx + QMI_HDR_LEN, body, body_len);
    }

    struct sockaddr_qrtr dst;
    memset(&dst, 0, sizeof(dst));
    dst.sq_family = AF_QIPCRTR;
    dst.sq_node   = node;
    dst.sq_port   = port;

    ssize_t sent = sendto(fd, tx, (size_t)QMI_HDR_LEN + body_len, 0,
                          (struct sockaddr *)&dst, sizeof(dst));
    if (sent < 0) return -1;

    *got_resp = 0;
    *got_ind  = 0;

    qmi_msg_t scratch;
    uint64_t deadline = now_ms() + (uint64_t)timeout_ms;

    while (1) {
        uint64_t now = now_ms();
        if (now >= deadline) break;
        int rem = (int)(deadline - now);

        int n = qrtr_recv(fd, NULL, NULL, scratch.buf, sizeof(scratch.buf), rem);
        if (n <= 0) break;
        if ((size_t)n < QMI_HDR_LEN) continue;

        uint8_t  flags = scratch.buf[0];
        uint16_t rt    = get_le16(scratch.buf + 1U);
        uint16_t mid   = get_le16(scratch.buf + 3U);
        uint16_t mlen  = get_le16(scratch.buf + 5U);
        if ((size_t)QMI_HDR_LEN + mlen > (size_t)n) continue;

        if (mid != msg_id) continue;

        if (flags == QMI_FLAG_RESPONSE && rt == txn && resp_out) {
            memcpy(resp_out->buf, scratch.buf, (size_t)QMI_HDR_LEN + mlen);
            resp_out->raw_len = (size_t)QMI_HDR_LEN + mlen;
            parse_tlvs(resp_out, mlen);
            *got_resp = 1;

            int err = resp_qmi_error(resp_out);
            if (err != 0 || !wait_ind) break;
            if (*got_ind) break;
        } else if (flags == QMI_FLAG_INDICATION && wait_ind && ind_out) {
            parse_tlvs(&scratch, mlen);
            if (match_ind_tok) {
                const qmi_tlv_t *tok_tlv = find_tlv(&scratch, 0x10U);
                if (!tok_tlv || tok_tlv->len != 4U ||
                    get_le32(tok_tlv->val) != ind_tok) {
                    continue;
                }
            }
            memcpy(ind_out->buf, scratch.buf, (size_t)QMI_HDR_LEN + mlen);
            ind_out->raw_len = (size_t)QMI_HDR_LEN + mlen;
            parse_tlvs(ind_out, mlen);
            *got_ind = 1;
            if (*got_resp) break;
        }
    }

    return 0;
}

/* ---- QMI_PDC helpers ---- */

static void decode_qmi_string(const qmi_tlv_t *tlv, char *out, size_t out_cap) {
    out[0] = '\0';
    if (!tlv || tlv->len == 0U || !tlv->val) return;

    const uint8_t *p = tlv->val;
    size_t len = tlv->len;
    /* QMI indication strings carry a guint8 length prefix when p[0] == len - 1 */
    if (p[0] == (uint8_t)(len - 1U)) {
        p++;
        len--;
    }
    while (len > 0U && p[len - 1U] == '\0') {
        len--;
    }
    if (len >= out_cap) len = out_cap - 1U;
    memcpy(out, p, len);
    out[len] = '\0';
}

static int pdc_get_info(int fd, uint32_t node, uint32_t port, uint16_t *txn,
                        uint32_t ctype, const uint8_t *cid, uint8_t cid_len,
                        pdc_profile_t *out, int *qmi_err_out) {
    uint8_t body[256];
    uint8_t id_tlv[5U + MAX_CONFIG_ID_LEN];
    if (cid_len == 0U || cid_len > MAX_CONFIG_ID_LEN) return -1;

    put_le32(id_tlv, ctype);
    id_tlv[4] = cid_len;
    memcpy(id_tlv + 5U, cid, cid_len);

    uint16_t cur_txn = (*txn)++;
    size_t off = 0;
    off = tlv_append(body, off, sizeof(body), 0x01U, id_tlv, (uint16_t)(5U + cid_len));
    off = tlv_append_u32(body, off, sizeof(body), 0x10U, (uint32_t)cur_txn);

    qmi_msg_t resp, ind;
    int got_r = 0, got_i = 0;
    if (qmi_transact(fd, node, port, cur_txn, PDC_GET_CONFIG_INFO,
                     body, (uint16_t)off, 1, 1, (uint32_t)cur_txn,
                     4000, &resp, &got_r, &ind, &got_i) < 0) {
        return -1;
    }
    if (!got_r) {
        if (qmi_err_out) *qmi_err_out = -1;
        return -1;
    }
    int rerr = resp_qmi_error(&resp);
    if (rerr != 0) {
        if (qmi_err_out) *qmi_err_out = rerr;
        return -1;
    }
    if (!got_i) {
        if (qmi_err_out) *qmi_err_out = -1;
        return -1;
    }
    int ierr = ind_qmi_error(&ind);
    if (ierr != 0) {
        if (qmi_err_out) *qmi_err_out = ierr;
        return -1;
    }

    uint8_t saved_cid[MAX_CONFIG_ID_LEN];
    memcpy(saved_cid, cid, cid_len);
    memset(out, 0, sizeof(*out));
    out->ctype  = ctype;
    out->id_len = cid_len;
    memcpy(out->id, saved_cid, cid_len);

    const qmi_tlv_t *tsz  = find_tlv(&ind, 0x11U);
    const qmi_tlv_t *tdsc = find_tlv(&ind, 0x12U);
    const qmi_tlv_t *tver = find_tlv(&ind, 0x13U);

    out->size    = (tsz && tsz->len == 4U)   ? get_le32(tsz->val)  : 0U;
    out->version = (tver && tver->len == 4U) ? get_le32(tver->val) : 0U;
    decode_qmi_string(tdsc, out->desc, sizeof(out->desc));
    if (qmi_err_out) *qmi_err_out = 0;
    return 0;
}

static void print_profile_json(const pdc_profile_t *p, int include_type) {
    putchar('{');
    if (include_type) {
        printf("\"type\":%u,", p->ctype);
    }
    fputs("\"id\":\"", stdout);
    print_hex(p->id, p->id_len);
    fputs("\",\"description\":", stdout);
    json_print_escaped(p->desc);
    printf(",\"version\":%u,\"version_hex\":\"0x%08x\",\"size\":%u}",
           p->version, p->version, p->size);
}

/* ---- Subcommands ---- */

static int cmd_probe(void) {
    int pdc_fd = -1, nas_fd = -1, dms_fd = -1;
    uint32_t pdc_node = 0, pdc_port = 0;
    uint32_t nas_node = 0, nas_port = 0;
    uint32_t dms_node = 0, dms_port = 0;

    int pdc_ok = (qrtr_open_and_lookup(QMI_SVC_PDC, &pdc_fd, &pdc_node, &pdc_port, 1500) == 0);
    int pdc_err = pdc_ok ? 0 : errno;
    if (pdc_ok) close(pdc_fd);

    if (!pdc_ok && (pdc_err == EPERM || pdc_err == EACCES || pdc_err == EAFNOSUPPORT)) {
        json_fail("AF_QIPCRTR socket access denied (root required)", "probe", -1, pdc_err);
        return 1;
    }

    int nas_ok = (qrtr_open_and_lookup(QMI_SVC_NAS, &nas_fd, &nas_node, &nas_port, 1500) == 0);
    if (nas_ok) close(nas_fd);

    int dms_ok = (qrtr_open_and_lookup(QMI_SVC_DMS, &dms_fd, &dms_node, &dms_port, 1500) == 0);
    if (dms_ok) close(dms_fd);

    printf("{\"ok\":true,\"pdc\":{\"available\":%s,\"node\":", pdc_ok ? "true" : "false");
    if (pdc_ok) printf("%u,\"port\":%u", pdc_node, pdc_port);
    else        fputs("null,\"port\":null", stdout);

    printf("},\"nas\":{\"available\":%s,\"node\":", nas_ok ? "true" : "false");
    if (nas_ok) printf("%u,\"port\":%u", nas_node, nas_port);
    else        fputs("null,\"port\":null", stdout);

    printf("},\"dms\":{\"available\":%s,\"node\":", dms_ok ? "true" : "false");
    if (dms_ok) printf("%u,\"port\":%u", dms_node, dms_port);
    else        fputs("null,\"port\":null", stdout);

    fputs("}}\n", stdout);
    return 0;
}

static int pdc_get_selected(int fd, uint32_t node, uint32_t port, uint16_t *txn,
                            uint32_t sub, int include_slot, uint32_t slot,
                            qmi_msg_t *ind_out, int *got_ind_out, int *eff_err_out) {
    uint8_t body[64];
    uint16_t cur_txn = (*txn)++;
    size_t off = 0;
    off = tlv_append_u32(body, off, sizeof(body), 0x01U, PDC_CONFIG_TYPE_SW);
    off = tlv_append_u32(body, off, sizeof(body), 0x10U, (uint32_t)cur_txn);
    off = tlv_append_u32(body, off, sizeof(body), 0x11U, sub);
    if (include_slot) {
        off = tlv_append_u32(body, off, sizeof(body), 0x12U, slot);
    }

    qmi_msg_t resp;
    int got_r = 0, got_i = 0;
    if (qmi_transact(fd, node, port, cur_txn, PDC_GET_SELECTED_CONFIG,
                     body, (uint16_t)off, 1, 1, (uint32_t)cur_txn,
                     5000, &resp, &got_r, ind_out, &got_i) < 0) {
        if (got_ind_out) *got_ind_out = 0;
        if (eff_err_out) *eff_err_out = -1;
        return -1;
    }

    int rerr = got_r ? resp_qmi_error(&resp) : -1;
    int ierr = got_i ? ind_qmi_error(ind_out) : -1;
    int eff_err = (rerr != 0) ? rerr : ierr;
    if (got_ind_out) *got_ind_out = got_i;
    if (eff_err_out) *eff_err_out = eff_err;
    return 0;
}

static int pdc_is_active_id(int fd, uint32_t node, uint32_t port, uint16_t *txn,
                            uint32_t sub, const uint8_t *cid, size_t cid_len) {
    qmi_msg_t ind;
    int got_i = 0, eff_err = -1;
    if (pdc_get_selected(fd, node, port, txn, sub, 1, sub, &ind, &got_i, &eff_err) < 0 ||
        eff_err != 0) {
        qmi_msg_t ind2;
        int got_i2 = 0, err2 = -1;
        if (pdc_get_selected(fd, node, port, txn, sub, 0, 0, &ind2, &got_i2, &err2) == 0 &&
            err2 == 0) {
            ind = ind2;
            got_i = got_i2;
            eff_err = err2;
        }
    }
    if (!got_i || eff_err != 0) return 0;
    const qmi_tlv_t *t_act = find_tlv(&ind, 0x11U);
    if (!t_act || t_act->len < 1U + cid_len) return 0;
    if ((size_t)t_act->val[0] != cid_len) return 0;
    return memcmp(t_act->val + 1U, cid, cid_len) == 0 ? 1 : 0;
}

static void print_active_subs_array(int fd, uint32_t node, uint32_t port) {
    uint16_t txn = 1;
    putchar('[');

    for (uint32_t sub = 0; sub < 2U; sub++) {
        qmi_msg_t ind;
        int got_i = 0, eff_err = -1;
        int tr_ok = (pdc_get_selected(fd, node, port, &txn, sub, 1, sub,
                                      &ind, &got_i, &eff_err) == 0);
        if (!tr_ok || eff_err != 0) {
            qmi_msg_t ind2;
            int got_i2 = 0, err2 = -1;
            if (pdc_get_selected(fd, node, port, &txn, sub, 0, 0,
                                 &ind2, &got_i2, &err2) == 0 && err2 == 0) {
                ind = ind2;
                got_i = got_i2;
                eff_err = err2;
                tr_ok = 1;
            }
        }
        if (!tr_ok) {
            if (sub > 0U) putchar(',');
            printf("{\"sub\":%u,\"slot\":%u,\"error\":-1,\"active\":null,\"pending\":null}",
                   sub, sub);
            continue;
        }

        if (sub > 0U) putchar(',');
        printf("{\"sub\":%u,\"slot\":%u,", sub, sub);
        printf("\"error\":%d,", eff_err);

        const qmi_tlv_t *t_act  = got_i ? find_tlv(&ind, 0x11U) : NULL;
        const qmi_tlv_t *t_pend = got_i ? find_tlv(&ind, 0x12U) : NULL;

        fputs("\"active\":", stdout);
        if (t_act && t_act->len >= 2U &&
            t_act->val[0] > 0U && t_act->val[0] <= MAX_CONFIG_ID_LEN &&
            (size_t)t_act->val[0] + 1U <= t_act->len) {
            pdc_profile_t prof;
            if (pdc_get_info(fd, node, port, &txn, PDC_CONFIG_TYPE_SW,
                             t_act->val + 1U, t_act->val[0], &prof, NULL) == 0) {
                print_profile_json(&prof, 0);
            } else {
                fputs("{\"id\":\"", stdout);
                print_hex(t_act->val + 1U, t_act->val[0]);
                fputs("\",\"description\":\"\",\"version\":0,\"version_hex\":\"0x00000000\",\"size\":0}", stdout);
            }
        } else {
            fputs("null", stdout);
        }

        fputs(",\"pending\":", stdout);
        if (t_pend && t_pend->len >= 2U &&
            t_pend->val[0] > 0U && t_pend->val[0] <= MAX_CONFIG_ID_LEN &&
            (size_t)t_pend->val[0] + 1U <= t_pend->len) {
            pdc_profile_t prof;
            if (pdc_get_info(fd, node, port, &txn, PDC_CONFIG_TYPE_SW,
                             t_pend->val + 1U, t_pend->val[0], &prof, NULL) == 0) {
                print_profile_json(&prof, 0);
            } else {
                fputs("{\"id\":\"", stdout);
                print_hex(t_pend->val + 1U, t_pend->val[0]);
                fputs("\",\"description\":\"\",\"version\":0,\"version_hex\":\"0x00000000\",\"size\":0}", stdout);
            }
        } else {
            fputs("null", stdout);
        }

        putchar('}');
    }

    putchar(']');
}

static int cmd_active(void) {
    int fd = -1;
    uint32_t node = 0, port = 0;
    if (qrtr_open_and_lookup(QMI_SVC_PDC, &fd, &node, &port, 1500) < 0) {
        json_fail("Failed to locate QMI_PDC service", "lookup", -1, errno);
        return 1;
    }

    fputs("{\"ok\":true,\"subs\":", stdout);
    print_active_subs_array(fd, node, port);
    fputs("}\n", stdout);
    close(fd);
    return 0;
}

static int profile_seen(const pdc_profile_t *arr, size_t count,
                        uint32_t ctype, const uint8_t *cid, uint8_t cid_len) {
    for (size_t i = 0; i < count; i++) {
        if (arr[i].ctype == ctype && arr[i].id_len == cid_len &&
            memcmp(arr[i].id, cid, cid_len) == 0) {
            return 1;
        }
    }
    return 0;
}

static int cmd_list(void) {
    int fd = -1;
    uint32_t node = 0, port = 0;
    if (qrtr_open_and_lookup(QMI_SVC_PDC, &fd, &node, &port, 1500) < 0) {
        json_fail("Failed to locate QMI_PDC service", "lookup", -1, errno);
        return 1;
    }

    pdc_profile_t *profiles = calloc(MAX_PROFILES, sizeof(pdc_profile_t));
    if (!profiles) {
        close(fd);
        json_fail("Out of memory", "alloc", -1, ENOMEM);
        return 1;
    }

    size_t total = 0;
    uint16_t txn = 1;

    /* Qualcomm QMI_PDC pagination requires a CONSTANT ind_token across pages */
    for (int page = 0; page < 50 && total < MAX_PROFILES; page++) {
        uint8_t body[64];
        uint16_t cur_txn = txn++;
        size_t off = 0;
        off = tlv_append_u32(body, off, sizeof(body), 0x10U, PDC_LIST_IND_TOKEN);
        off = tlv_append_u32(body, off, sizeof(body), 0x11U, PDC_CONFIG_TYPE_SW);
        off = tlv_append_u8(body, off, sizeof(body), 0x12U, 1U); /* multi_support=1 */

        qmi_msg_t resp, ind;
        int got_r = 0, got_i = 0;
        if (qmi_transact(fd, node, port, cur_txn, PDC_LIST_CONFIGS,
                         body, (uint16_t)off, 1, 1, PDC_LIST_IND_TOKEN,
                         5000, &resp, &got_r, &ind, &got_i) < 0) {
            free(profiles);
            close(fd);
            json_fail("Transport failure during LIST_CONFIGS", "list", -1, errno);
            return 1;
        }

        if (!got_r) {
            free(profiles);
            close(fd);
            json_fail("Timeout waiting for LIST_CONFIGS response", "list", -1, ETIMEDOUT);
            return 1;
        }

        int rerr = resp_qmi_error(&resp);
        if (rerr != 0) {
            free(profiles);
            close(fd);
            json_fail("QMI LIST_CONFIGS response error", "list", rerr, 0);
            return 1;
        }
        if (!got_i) {
            free(profiles);
            close(fd);
            json_fail("Timeout waiting for LIST_CONFIGS indication", "list", -1, ETIMEDOUT);
            return 1;
        }

        int ierr = ind_qmi_error(&ind);
        if (ierr != 0) {
            free(profiles);
            close(fd);
            json_fail("QMI LIST_CONFIGS indication error", "list", ierr, 0);
            return 1;
        }

        const qmi_tlv_t *t_list = find_tlv(&ind, 0x11U);
        const qmi_tlv_t *t_more = find_tlv(&ind, 0x12U);
        if (!t_list || t_list->len < 1U) break;

        uint8_t cnt = t_list->val[0];
        size_t pos = 1U;
        size_t new_in_page = 0;

        for (uint8_t k = 0; k < cnt; k++) {
            if (pos + 5U > t_list->len) break;
            uint32_t ctype = get_le32(t_list->val + pos);
            uint8_t  clen  = t_list->val[pos + 4U];
            pos += 5U;
            if (pos + clen > t_list->len) break;

            if (clen > 0U && clen <= MAX_CONFIG_ID_LEN && total < MAX_PROFILES) {
                if (!profile_seen(profiles, total, ctype, t_list->val + pos, clen)) {
                    profiles[total].ctype  = ctype;
                    profiles[total].id_len = clen;
                    memcpy(profiles[total].id, t_list->val + pos, clen);
                    total++;
                    new_in_page++;
                }
            }
            pos += clen;
        }

        uint8_t more = (t_more && t_more->len >= 1U) ? t_more->val[0] : 0U;
        if (more == 0U || new_in_page == 0U) break;
    }

    for (size_t i = 0; i < total; i++) {
        pdc_get_info(fd, node, port, &txn,
                     profiles[i].ctype, profiles[i].id, profiles[i].id_len,
                     &profiles[i], NULL);
    }

    printf("{\"ok\":true,\"count\":%zu,\"profiles\":[", total);
    for (size_t i = 0; i < total; i++) {
        if (i > 0U) putchar(',');
        print_profile_json(&profiles[i], 1);
    }
    fputs("]}\n", stdout);

    free(profiles);
    close(fd);
    return 0;
}

static void print_rat_array(uint16_t mask) {
    static const struct {
        uint16_t bit;
        const char *name;
    } rats[] = {
        { (uint16_t)(1U << 0), "CDMA1x"  },
        { (uint16_t)(1U << 1), "EVDO"    },
        { (uint16_t)(1U << 2), "GSM"     },
        { (uint16_t)(1U << 3), "UMTS"    },
        { (uint16_t)(1U << 4), "LTE"     },
        { (uint16_t)(1U << 5), "TDSCDMA" },
        { (uint16_t)(1U << 6), "NR5G"    },
    };
    int first = 1;
    putchar('[');
    for (size_t i = 0; i < sizeof(rats) / sizeof(rats[0]); i++) {
        if (mask & rats[i].bit) {
            if (!first) putchar(',');
            json_print_escaped(rats[i].name);
            first = 0;
        }
    }
    putchar(']');
}

static void print_band_bitmask(const qmi_tlv_t *tlv, size_t max_bytes) {
    putchar('[');
    if (tlv && tlv->len > 0U && tlv->val) {
        size_t nbytes = (tlv->len < max_bytes) ? tlv->len : max_bytes;
        int first = 1;
        for (size_t byte_i = 0; byte_i < nbytes; byte_i++) {
            uint8_t b = tlv->val[byte_i];
            if (b == 0U) continue;
            for (unsigned int bit_i = 0; bit_i < 8U; bit_i++) {
                if ((b >> bit_i) & 1U) {
                    if (!first) putchar(',');
                    printf("%zu", byte_i * 8U + bit_i + 1U);
                    first = 0;
                }
            }
        }
    }
    putchar(']');
}

static const char *radio_if_name(uint8_t rif) {
    switch (rif) {
        case 0x01U: return "CDMA1x";
        case 0x02U: return "EVDO";
        case 0x04U: return "GSM";
        case 0x05U: return "UMTS";
        case 0x08U: return "LTE";
        case 0x09U: return "TDSCDMA";
        case 0x0CU: return "NR5G";
        default:    return "UNKNOWN";
    }
}

static uint32_t dl_bw_to_khz(uint32_t bw_enum) {
    switch (bw_enum) {
        case 0U:  return 1400U;
        case 1U:  return 3000U;
        case 2U:  return 5000U;
        case 3U:  return 10000U;
        case 4U:  return 15000U;
        case 5U:  return 20000U;
        case 6U:  return 5000U;
        case 7U:  return 10000U;
        case 8U:  return 15000U;
        case 9U:  return 20000U;
        case 10U: return 25000U;
        case 11U: return 30000U;
        case 12U: return 40000U;
        case 13U: return 50000U;
        case 14U: return 60000U;
        case 15U: return 80000U;
        case 16U: return 90000U;
        case 17U: return 100000U;
        case 18U: return 200000U;
        case 19U: return 400000U;
        case 22U: return 5000U;
        case 23U: return 10000U;
        case 24U: return 70000U;
        default:  return 0U;
    }
}

static void active_band_label(uint16_t code, char *out, size_t cap) {
    if (code >= 120U && code <= 133U) {
        snprintf(out, cap, "B%u", (unsigned int)(code - 119U));
        return;
    }
    if (code == 134U) {
        snprintf(out, cap, "B17");
        return;
    }
    if (code >= 135U && code <= 142U) {
        snprintf(out, cap, "B%u", (unsigned int)(code - 102U));
        return;
    }
    if (code >= 143U && code <= 146U) {
        snprintf(out, cap, "B%u", (unsigned int)(code - 125U));
        return;
    }
    switch (code) {
        case 147U: snprintf(out, cap, "B24"); return;
        case 148U: snprintf(out, cap, "B25"); return;
        case 149U: snprintf(out, cap, "B41"); return;
        case 150U: snprintf(out, cap, "B42"); return;
        case 151U: snprintf(out, cap, "B43"); return;
        case 152U: snprintf(out, cap, "B23"); return;
        case 153U: snprintf(out, cap, "B26"); return;
        case 154U: snprintf(out, cap, "B32"); return;
        case 155U: snprintf(out, cap, "B125"); return;
        case 156U: snprintf(out, cap, "B126"); return;
        case 157U: snprintf(out, cap, "B127"); return;
        case 158U: snprintf(out, cap, "B28"); return;
        case 159U: snprintf(out, cap, "B29"); return;
        case 160U: snprintf(out, cap, "B30"); return;
        case 161U: snprintf(out, cap, "B66"); return;
        case 162U: snprintf(out, cap, "B250"); return;
        case 163U: snprintf(out, cap, "B46"); return;
        case 164U: snprintf(out, cap, "B27"); return;
        case 165U: snprintf(out, cap, "B31"); return;
        case 166U: snprintf(out, cap, "B47"); return;
        case 167U: snprintf(out, cap, "B48"); return;
        case 168U: snprintf(out, cap, "B71"); return;

        case 250U: snprintf(out, cap, "n1"); return;
        case 251U: snprintf(out, cap, "n2"); return;
        case 252U: snprintf(out, cap, "n3"); return;
        case 253U: snprintf(out, cap, "n5"); return;
        case 254U: snprintf(out, cap, "n7"); return;
        case 255U: snprintf(out, cap, "n8"); return;
        case 256U: snprintf(out, cap, "n20"); return;
        case 257U: snprintf(out, cap, "n28"); return;
        case 258U: snprintf(out, cap, "n38"); return;
        case 259U: snprintf(out, cap, "n41"); return;
        case 260U: snprintf(out, cap, "n50"); return;
        case 261U: snprintf(out, cap, "n51"); return;
        case 262U: snprintf(out, cap, "n66"); return;
        case 263U: snprintf(out, cap, "n70"); return;
        case 264U: snprintf(out, cap, "n71"); return;
        case 265U: snprintf(out, cap, "n74"); return;
        case 266U: snprintf(out, cap, "n75"); return;
        case 267U: snprintf(out, cap, "n76"); return;
        case 268U: snprintf(out, cap, "n77"); return;
        case 269U: snprintf(out, cap, "n78"); return;
        case 270U: snprintf(out, cap, "n79"); return;
        case 271U: snprintf(out, cap, "n80"); return;
        case 272U: snprintf(out, cap, "n81"); return;
        case 273U: snprintf(out, cap, "n82"); return;
        case 274U: snprintf(out, cap, "n83"); return;
        case 275U: snprintf(out, cap, "n84"); return;
        case 276U: snprintf(out, cap, "n85"); return;
        case 277U: snprintf(out, cap, "n257"); return;
        case 278U: snprintf(out, cap, "n258"); return;
        case 279U: snprintf(out, cap, "n259"); return;
        case 280U: snprintf(out, cap, "n260"); return;
        case 281U: snprintf(out, cap, "n261"); return;
        case 282U: snprintf(out, cap, "n12"); return;
        case 283U: snprintf(out, cap, "n25"); return;
        case 284U: snprintf(out, cap, "n34"); return;
        case 285U: snprintf(out, cap, "n39"); return;
        case 286U: snprintf(out, cap, "n40"); return;
        case 287U: snprintf(out, cap, "n65"); return;
        case 288U: snprintf(out, cap, "n86"); return;
        case 289U: snprintf(out, cap, "n48"); return;
        case 290U: snprintf(out, cap, "n14"); return;
        case 291U: snprintf(out, cap, "n13"); return;
        case 292U: snprintf(out, cap, "n18"); return;
        case 293U: snprintf(out, cap, "n26"); return;
        case 294U: snprintf(out, cap, "n30"); return;
        case 295U: snprintf(out, cap, "n29"); return;
        case 296U: snprintf(out, cap, "n53"); return;
        case 297U: snprintf(out, cap, "n46"); return;
        case 298U: snprintf(out, cap, "n91"); return;
        case 299U: snprintf(out, cap, "n92"); return;
        case 300U: snprintf(out, cap, "n93"); return;
        case 301U: snprintf(out, cap, "n94"); return;
        case 315U: snprintf(out, cap, "n100"); return;
        case 316U: snprintf(out, cap, "n101"); return;

        case 80U:  snprintf(out, cap, "WCDMA B1"); return;
        case 81U:  snprintf(out, cap, "WCDMA B2"); return;
        case 82U:  snprintf(out, cap, "WCDMA B3"); return;
        case 83U:  snprintf(out, cap, "WCDMA B4"); return;
        case 84U:  snprintf(out, cap, "WCDMA B5"); return;
        case 85U:  snprintf(out, cap, "WCDMA B6"); return;
        case 86U:  snprintf(out, cap, "WCDMA B7"); return;
        case 87U:  snprintf(out, cap, "WCDMA B8"); return;
        case 88U:  snprintf(out, cap, "WCDMA B9"); return;
        case 90U:  snprintf(out, cap, "WCDMA B11"); return;
        case 91U:  snprintf(out, cap, "WCDMA B19"); return;
        default:
            if (code >= 40U && code <= 51U) {
                snprintf(out, cap, "GSM");
            } else {
                snprintf(out, cap, "Band %u", (unsigned int)code);
            }
            return;
    }
}

static uint32_t find_bw_for_rif(const qmi_tlv_t *t_bw, uint8_t rif) {
    if (!t_bw || t_bw->len < 1U || !t_bw->val) return 0U;
    uint8_t cnt = t_bw->val[0];
    size_t pos = 1U;
    for (uint8_t i = 0; i < cnt; i++) {
        if (pos + 5U > t_bw->len) break;
        if (t_bw->val[pos] == rif) {
            return dl_bw_to_khz(get_le32(t_bw->val + pos + 1U));
        }
        pos += 5U;
    }
    return 0U;
}

static void print_rf_bands_json(const qmi_msg_t *r_rf) {
    putchar('[');
    if (r_rf) {
        const qmi_tlv_t *t_ext = find_tlv(r_rf, 0x11U);
        const qmi_tlv_t *t_bas = find_tlv(r_rf, 0x01U);
        const qmi_tlv_t *t_bw  = find_tlv(r_rf, 0x12U);
        int first = 1;

        if (t_ext && t_ext->len >= 1U && t_ext->val) {
            uint8_t cnt = t_ext->val[0];
            size_t pos = 1U;
            for (uint8_t i = 0; i < cnt; i++) {
                if (pos + 7U > t_ext->len) break;
                uint8_t  rif  = t_ext->val[pos];
                uint16_t band = get_le16(t_ext->val + pos + 1U);
                uint32_t chan = get_le32(t_ext->val + pos + 3U);
                uint32_t bwk  = find_bw_for_rif(t_bw, rif);
                char blabel[32];
                active_band_label(band, blabel, sizeof(blabel));
                if (!first) putchar(',');
                fputs("{\"rat\":", stdout);
                json_print_escaped(radio_if_name(rif));
                printf(",\"band_code\":%u,\"band\":", (unsigned int)band);
                json_print_escaped(blabel);
                printf(",\"channel\":%u,\"bw_khz\":%u}", chan, bwk);
                first = 0;
                pos += 7U;
            }
        } else if (t_bas && t_bas->len >= 1U && t_bas->val) {
            uint8_t cnt = t_bas->val[0];
            size_t pos = 1U;
            for (uint8_t i = 0; i < cnt; i++) {
                if (pos + 5U > t_bas->len) break;
                uint8_t  rif  = t_bas->val[pos];
                uint16_t band = get_le16(t_bas->val + pos + 1U);
                uint32_t chan = (uint32_t)get_le16(t_bas->val + pos + 3U);
                uint32_t bwk  = find_bw_for_rif(t_bw, rif);
                char blabel[32];
                active_band_label(band, blabel, sizeof(blabel));
                if (!first) putchar(',');
                fputs("{\"rat\":", stdout);
                json_print_escaped(radio_if_name(rif));
                printf(",\"band_code\":%u,\"band\":", (unsigned int)band);
                json_print_escaped(blabel);
                printf(",\"channel\":%u,\"bw_khz\":%u}", chan, bwk);
                first = 0;
                pos += 5U;
            }
        }
    }
    putchar(']');
}

static const char *scell_state_name(uint32_t st) {
    switch (st) {
        case 1U: return "STANDBY";
        case 2U: return "ACTIVATED";
        default: return "DECONFIGURED";
    }
}

static void print_ca_json(const qmi_msg_t *r_ca) {
    if (!r_ca) {
        fputs("null", stdout);
        return;
    }

    const qmi_tlv_t *t_pcell  = find_tlv(r_ca, 0x13U);
    const qmi_tlv_t *t_earfcn = find_tlv(r_ca, 0x16U);
    const qmi_tlv_t *t_sc_v2  = find_tlv(r_ca, 0x19U);
    const qmi_tlv_t *t_sc_v1  = find_tlv(r_ca, 0x15U);

    int has_pcell = (t_pcell && t_pcell->len >= 10U && t_pcell->val &&
                     get_le16(t_pcell->val + 8U) != 0U);

    fputs("{\"pcell\":", stdout);
    if (has_pcell) {
        uint16_t pci    = get_le16(t_pcell->val + 0U);
        uint32_t earfcn = (uint32_t)get_le16(t_pcell->val + 2U);
        uint32_t dl_bw  = dl_bw_to_khz(get_le32(t_pcell->val + 4U));
        uint16_t band   = get_le16(t_pcell->val + 8U);
        if (t_earfcn && t_earfcn->len >= 4U && t_earfcn->val) {
            earfcn = get_le32(t_earfcn->val);
        }
        char blabel[32];
        active_band_label(band, blabel, sizeof(blabel));
        printf("{\"idx\":0,\"pci\":%u,\"earfcn\":%u,\"bw_khz\":%u,\"band_code\":%u,\"band\":",
               (unsigned int)pci, earfcn, dl_bw, (unsigned int)band);
        json_print_escaped(blabel);
        fputs(",\"state\":2,\"state_name\":\"ACTIVATED\"}", stdout);
    } else {
        fputs("null", stdout);
    }

    fputs(",\"scells\":[", stdout);
    int first = 1;
    if (t_sc_v2 && t_sc_v2->len >= 1U && t_sc_v2->val) {
        uint8_t cnt = t_sc_v2->val[0];
        size_t pos = 1U;
        for (uint8_t i = 0; i < cnt; i++) {
            if (pos + 18U > t_sc_v2->len) break;
            uint16_t pci      = get_le16(t_sc_v2->val + pos + 0U);
            uint32_t earfcn   = get_le32(t_sc_v2->val + pos + 2U);
            uint32_t dl_bw    = dl_bw_to_khz(get_le32(t_sc_v2->val + pos + 6U));
            uint16_t band     = get_le16(t_sc_v2->val + pos + 10U);
            uint32_t st       = get_le32(t_sc_v2->val + pos + 12U);
            uint8_t  idx      = t_sc_v2->val[pos + 16U];
            uint8_t  ul_cfg   = t_sc_v2->val[pos + 17U];
            pos += 18U;
            if (st == 0U || band == 0U) continue;
            char blabel[32];
            active_band_label(band, blabel, sizeof(blabel));
            if (!first) putchar(',');
            printf("{\"idx\":%u,\"pci\":%u,\"earfcn\":%u,\"bw_khz\":%u,\"band_code\":%u,\"band\":",
                   (unsigned int)idx, (unsigned int)pci, earfcn, dl_bw, (unsigned int)band);
            json_print_escaped(blabel);
            printf(",\"state\":%u,\"state_name\":", st);
            json_print_escaped(scell_state_name(st));
            printf(",\"ul_configured\":%s}", ul_cfg ? "true" : "false");
            first = 0;
        }
    } else if (t_sc_v1 && t_sc_v1->len >= 1U && t_sc_v1->val) {
        uint8_t cnt = t_sc_v1->val[0];
        size_t pos = 1U;
        for (uint8_t i = 0; i < cnt; i++) {
            if (pos + 15U > t_sc_v1->len) break;
            uint16_t pci    = get_le16(t_sc_v1->val + pos + 0U);
            uint32_t earfcn = (uint32_t)get_le16(t_sc_v1->val + pos + 2U);
            uint32_t dl_bw  = dl_bw_to_khz(get_le32(t_sc_v1->val + pos + 4U));
            uint16_t band   = get_le16(t_sc_v1->val + pos + 8U);
            uint32_t st     = get_le32(t_sc_v1->val + pos + 10U);
            uint8_t  idx    = t_sc_v1->val[pos + 14U];
            pos += 15U;
            if (st == 0U || band == 0U) continue;
            char blabel[32];
            active_band_label(band, blabel, sizeof(blabel));
            if (!first) putchar(',');
            printf("{\"idx\":%u,\"pci\":%u,\"earfcn\":%u,\"bw_khz\":%u,\"band_code\":%u,\"band\":",
                   (unsigned int)idx, (unsigned int)pci, earfcn, dl_bw, (unsigned int)band);
            json_print_escaped(blabel);
            printf(",\"state\":%u,\"state_name\":", st);
            json_print_escaped(scell_state_name(st));
            fputs(",\"ul_configured\":false}", stdout);
            first = 0;
        }
    }
    fputs("]}", stdout);
}

static void print_signal_json(const qmi_msg_t *r_sig) {
    if (!r_sig) {
        fputs("null", stdout);
        return;
    }

    const qmi_tlv_t *t_lte    = find_tlv(r_sig, 0x14U);
    const qmi_tlv_t *t_nr     = find_tlv(r_sig, 0x17U);
    const qmi_tlv_t *t_nr_q   = find_tlv(r_sig, 0x18U);

    int lte_rssi = 0, lte_rssi_ok = 0;
    int lte_rsrq = 0, lte_rsrq_ok = 0;
    int lte_rsrp = 0, lte_rsrp_ok = 0;
    int lte_snr  = 0, lte_snr_ok  = 0;

    if (t_lte && t_lte->len >= 6U && t_lte->val) {
        int rssi = get_s8(t_lte->val[0]);
        int rsrq = get_s8(t_lte->val[1]);
        int rsrp = get_le_s16(t_lte->val + 2U);
        int snr  = get_le_s16(t_lte->val + 4U);

        if (rssi < 0 && rssi > -125) { lte_rssi = rssi; lte_rssi_ok = 1; }
        if (rsrq <= 0 && rsrq >= -40) { lte_rsrq = rsrq; lte_rsrq_ok = 1; }
        if (rsrp != -32768 && rsrp <= -20 && rsrp >= -160) { lte_rsrp = rsrp; lte_rsrp_ok = 1; }
        if (snr != -32768 && snr >= -400 && snr <= 500) { lte_snr = snr; lte_snr_ok = 1; }
    }

    int nr_rsrp = 0, nr_rsrp_ok = 0;
    int nr_snr  = 0, nr_snr_ok  = 0;
    int nr_rsrq = 0, nr_rsrq_ok = 0;

    if (t_nr && t_nr->len >= 4U && t_nr->val) {
        int rsrp = get_le_s16(t_nr->val + 0U);
        int snr  = get_le_s16(t_nr->val + 2U);
        if (rsrp != -32768 && rsrp <= -20 && rsrp >= -160) { nr_rsrp = rsrp; nr_rsrp_ok = 1; }
        if (snr != -32768 && snr >= -400 && snr <= 500) { nr_snr = snr; nr_snr_ok = 1; }
    }
    if (t_nr_q && t_nr_q->len >= 2U && t_nr_q->val) {
        int rsrq = get_le_s16(t_nr_q->val + 0U);
        if (rsrq != -32768 && rsrq <= 0 && rsrq >= -40) { nr_rsrq = rsrq; nr_rsrq_ok = 1; }
    }

    fputs("{\"lte\":", stdout);
    if (lte_rssi_ok || lte_rsrq_ok || lte_rsrp_ok || lte_snr_ok) {
        fputs("{\"rssi\":", stdout);
        if (lte_rssi_ok) printf("%d", lte_rssi); else fputs("null", stdout);
        fputs(",\"rsrq\":", stdout);
        if (lte_rsrq_ok) printf("%d", lte_rsrq); else fputs("null", stdout);
        fputs(",\"rsrp\":", stdout);
        if (lte_rsrp_ok) printf("%d", lte_rsrp); else fputs("null", stdout);
        fputs(",\"snr_tenth\":", stdout);
        if (lte_snr_ok) printf("%d", lte_snr); else fputs("null", stdout);
        putchar('}');
    } else {
        fputs("null", stdout);
    }

    fputs(",\"nr5g\":", stdout);
    if (nr_rsrp_ok || nr_rsrq_ok || nr_snr_ok) {
        fputs("{\"rsrp\":", stdout);
        if (nr_rsrp_ok) printf("%d", nr_rsrp); else fputs("null", stdout);
        fputs(",\"rsrq\":", stdout);
        if (nr_rsrq_ok) printf("%d", nr_rsrq); else fputs("null", stdout);
        fputs(",\"snr_tenth\":", stdout);
        if (nr_snr_ok) printf("%d", nr_snr); else fputs("null", stdout);
        putchar('}');
    } else {
        fputs("null", stdout);
    }
    putchar('}');
}

static void print_nas_subs_array(int fd, uint32_t node, uint32_t port) {
    uint16_t txn = 1;
    putchar('[');

    for (uint32_t sub = 0; sub < 2U; sub++) {
        uint8_t bind_body[16];
        size_t boff = tlv_append_u8(bind_body, 0U, sizeof(bind_body), 0x01U, (uint8_t)sub);
        qmi_msg_t r_bind, r_ssp, r_endc, r_rf, r_ca, r_sig, dummy_ind;
        int got_r = 0, got_i = 0;

        int bind_ok = 0;
        if (qmi_transact(fd, node, port, txn++, NAS_BIND_SUBSCRIPTION,
                         bind_body, (uint16_t)boff, 0, 0, 0,
                         2000, &r_bind, &got_r, &dummy_ind, &got_i) == 0 && got_r) {
            bind_ok = (resp_qmi_error(&r_bind) == 0);
        }

        int ssp_ok = 0;
        if (qmi_transact(fd, node, port, txn++, NAS_GET_SYS_SEL_PREF,
                         NULL, 0U, 0, 0, 0,
                         2500, &r_ssp, &got_r, &dummy_ind, &got_i) == 0 && got_r) {
            ssp_ok = (resp_qmi_error(&r_ssp) == 0);
        }

        int endc_ok = 0;
        if (qmi_transact(fd, node, port, txn++, NAS_GET_ENDC_CONFIG,
                         NULL, 0U, 0, 0, 0,
                         2500, &r_endc, &got_r, &dummy_ind, &got_i) == 0 && got_r) {
            endc_ok = (resp_qmi_error(&r_endc) == 0);
        }

        int rf_ok = 0;
        if (qmi_transact(fd, node, port, txn++, NAS_GET_RF_BAND_INFO,
                         NULL, 0U, 0, 0, 0,
                         1500, &r_rf, &got_r, &dummy_ind, &got_i) == 0 && got_r) {
            rf_ok = (resp_qmi_error(&r_rf) == 0);
        }

        int ca_ok = 0;
        if (qmi_transact(fd, node, port, txn++, NAS_GET_LTE_CPHY_CA_INFO,
                         NULL, 0U, 0, 0, 0,
                         1500, &r_ca, &got_r, &dummy_ind, &got_i) == 0 && got_r) {
            ca_ok = (resp_qmi_error(&r_ca) == 0);
        }

        int sig_ok = 0;
        if (qmi_transact(fd, node, port, txn++, NAS_GET_SIG_INFO,
                         NULL, 0U, 0, 0, 0,
                         1500, &r_sig, &got_r, &dummy_ind, &got_i) == 0 && got_r) {
            sig_ok = (resp_qmi_error(&r_sig) == 0);
        }

        const qmi_tlv_t *t_mp   = ssp_ok ? find_tlv(&r_ssp, 0x11U) : NULL;
        const qmi_tlv_t *t_dis  = ssp_ok ? find_tlv(&r_ssp, 0x22U) : NULL;
        const qmi_tlv_t *t_nrd  = ssp_ok ? find_tlv(&r_ssp, 0x2bU) : NULL;
        const qmi_tlv_t *t_sa   = ssp_ok ? find_tlv(&r_ssp, 0x2cU) : NULL;
        const qmi_tlv_t *t_nsa  = ssp_ok ? find_tlv(&r_ssp, 0x2dU) : NULL;
        const qmi_tlv_t *t_el   = ssp_ok ? find_tlv(&r_ssp, 0x23U) : NULL;
        const qmi_tlv_t *t_l    = ssp_ok ? find_tlv(&r_ssp, 0x15U) : NULL;

        uint16_t mode_pref      = (t_mp  && t_mp->len  >= 2U) ? get_le16(t_mp->val)  : 0U;
        uint16_t disabled_modes = (t_dis && t_dis->len >= 2U) ? get_le16(t_dis->val) : 0U;

        const qmi_tlv_t *t_endc_en  = endc_ok ? find_tlv(&r_endc, 0x10U) : NULL;
        const qmi_tlv_t *t_scg_rel  = endc_ok ? find_tlv(&r_endc, 0x11U) : NULL;

        if (sub > 0U) putchar(',');
        printf("{\"sub\":%u,\"bound\":%s,\"ssp_ok\":%s,"
               "\"mode_pref\":%u,\"mode_pref_hex\":\"0x%04x\",\"rats\":",
               sub,
               bind_ok ? "true" : "false",
               ssp_ok  ? "true" : "false",
               (unsigned int)mode_pref, (unsigned int)mode_pref);
        print_rat_array(mode_pref);

        printf(",\"disabled_modes\":%u,\"disabled_modes_hex\":\"0x%04x\",\"disabled_rats\":",
               (unsigned int)disabled_modes, (unsigned int)disabled_modes);
        print_rat_array(disabled_modes);

        fputs(",\"nr5g_disable_mode\":", stdout);
        if (t_nrd && t_nrd->len >= 4U) {
            printf("%u", get_le32(t_nrd->val));
        } else if (t_nrd && t_nrd->len >= 1U) {
            printf("%u", (unsigned int)t_nrd->val[0]);
        } else {
            fputs("null", stdout);
        }

        fputs(",\"endc_enabled\":", stdout);
        if (t_endc_en && t_endc_en->len >= 1U) {
            fputs(t_endc_en->val[0] ? "true" : "false", stdout);
        } else {
            fputs("null", stdout);
        }

        fputs(",\"immediate_scg_release\":", stdout);
        if (t_scg_rel && t_scg_rel->len >= 1U) {
            fputs(t_scg_rel->val[0] ? "true" : "false", stdout);
        } else {
            fputs("null", stdout);
        }

        fputs(",\"nr5g_sa_bands\":", stdout);
        print_band_bitmask(t_sa, 64U);

        fputs(",\"nr5g_nsa_bands\":", stdout);
        print_band_bitmask(t_nsa, 64U);

        fputs(",\"lte_bands\":", stdout);
        if (t_el && t_el->len >= 8U) {
            print_band_bitmask(t_el, 32U);
        } else {
            print_band_bitmask(t_l, 8U);
        }

        fputs(",\"rf_bands\":", stdout);
        print_rf_bands_json(rf_ok ? &r_rf : NULL);

        fputs(",\"ca\":", stdout);
        print_ca_json(ca_ok ? &r_ca : NULL);

        fputs(",\"signal\":", stdout);
        print_signal_json(sig_ok ? &r_sig : NULL);

        putchar('}');
    }

    putchar(']');
}

static int cmd_nas(void) {
    int fd = -1;
    uint32_t node = 0, port = 0;
    if (qrtr_open_and_lookup(QMI_SVC_NAS, &fd, &node, &port, 1500) < 0) {
        json_fail("Failed to locate QMI_NAS service", "lookup", -1, errno);
        return 1;
    }

    fputs("{\"ok\":true,\"subs\":", stdout);
    print_nas_subs_array(fd, node, port);
    fputs("}\n", stdout);
    close(fd);
    return 0;
}

static void print_u16_band_list(const qmi_tlv_t *tlv) {
    putchar('[');
    if (tlv && tlv->len >= 2U && tlv->val) {
        uint16_t cnt = get_le16(tlv->val);
        size_t max_cnt = (tlv->len - 2U) / 2U;
        if ((size_t)cnt > max_cnt) cnt = (uint16_t)max_cnt;
        for (uint16_t i = 0; i < cnt; i++) {
            if (i > 0U) putchar(',');
            printf("%u", (unsigned int)get_le16(tlv->val + 2U + (size_t)i * 2U));
        }
    }
    putchar(']');
}

static int cmd_dms(void) {
    int fd = -1;
    uint32_t node = 0, port = 0;
    if (qrtr_open_and_lookup(QMI_SVC_DMS, &fd, &node, &port, 1500) < 0) {
        json_fail("Failed to locate QMI_DMS service", "lookup", -1, errno);
        return 1;
    }

    qmi_msg_t resp, dummy_ind;
    int got_r = 0, got_i = 0;
    if (qmi_transact(fd, node, port, 1U, DMS_GET_BAND_CAPABILITY,
                     NULL, 0U, 0, 0, 0,
                     2500, &resp, &got_r, &dummy_ind, &got_i) < 0 || !got_r) {
        int saved = errno;
        close(fd);
        json_fail("DMS_GET_BAND_CAPABILITY request failed or timed out", "dms_bands", -1, saved);
        return 1;
    }

    int rerr = resp_qmi_error(&resp);
    if (rerr != 0) {
        close(fd);
        json_fail("DMS_GET_BAND_CAPABILITY response error", "dms_bands", rerr, 0);
        return 1;
    }

    const qmi_tlv_t *t_lte_mask = find_tlv(&resp, 0x10U);
    const qmi_tlv_t *t_lte_ext  = find_tlv(&resp, 0x12U);
    const qmi_tlv_t *t_nr5g     = find_tlv(&resp, 0x13U);

    fputs("{\"ok\":true,\"hw_lte_bands\":", stdout);
    if (t_lte_ext && t_lte_ext->len >= 2U) {
        print_u16_band_list(t_lte_ext);
    } else {
        print_band_bitmask(t_lte_mask, 8U);
    }

    fputs(",\"hw_nr5g_bands\":", stdout);
    print_u16_band_list(t_nr5g);
    fputs("}\n", stdout);

    close(fd);
    return 0;
}

static int cmd_telemetry(void) {
    int pdc_fd = -1, nas_fd = -1;
    uint32_t pdc_node = 0, pdc_port = 0;
    uint32_t nas_node = 0, nas_port = 0;

    int pdc_ok = (qrtr_open_and_lookup(QMI_SVC_PDC, &pdc_fd, &pdc_node, &pdc_port, 1500) == 0);
    int pdc_err = pdc_ok ? 0 : errno;
    int nas_ok = (qrtr_open_and_lookup(QMI_SVC_NAS, &nas_fd, &nas_node, &nas_port, 1500) == 0);
    int nas_err = nas_ok ? 0 : errno;

    if (!pdc_ok && !nas_ok) {
        json_fail("Failed to locate QMI_PDC and QMI_NAS services", "lookup", -1,
                  pdc_err ? pdc_err : nas_err);
        return 1;
    }

    printf("{\"ok\":true,\"pdc_ok\":%s,\"nas_ok\":%s,\"active\":",
           pdc_ok ? "true" : "false",
           nas_ok ? "true" : "false");
    if (pdc_ok) {
        print_active_subs_array(pdc_fd, pdc_node, pdc_port);
        close(pdc_fd);
    } else {
        fputs("[]", stdout);
    }

    fputs(",\"nas\":", stdout);
    if (nas_ok) {
        print_nas_subs_array(nas_fd, nas_node, nas_port);
        close(nas_fd);
    } else {
        fputs("[]", stdout);
    }

    fputs("}\n", stdout);
    return 0;
}

typedef struct {
    int         ok;
    const char *msg;
    const char *stage;
    int         qmi_err;
    int         sys_errno;
} switch_step_res_t;

static switch_step_res_t pdc_set_selected(int fd, uint32_t node, uint32_t port,
                                          uint16_t *txn, uint32_t sub,
                                          int include_slot, uint32_t slot,
                                          const uint8_t *cid, size_t cid_len) {
    uint8_t body[256];
    uint8_t id_tlv[5U + MAX_CONFIG_ID_LEN];
    put_le32(id_tlv, PDC_CONFIG_TYPE_SW);
    id_tlv[4] = (uint8_t)cid_len;
    memcpy(id_tlv + 5U, cid, cid_len);

    uint16_t set_txn = (*txn)++;
    size_t off = 0;
    off = tlv_append(body, off, sizeof(body), 0x01U, id_tlv, (uint16_t)(5U + cid_len));
    off = tlv_append_u32(body, off, sizeof(body), 0x10U, (uint32_t)set_txn);
    off = tlv_append_u32(body, off, sizeof(body), 0x11U, sub);
    if (include_slot) {
        off = tlv_append_u32(body, off, sizeof(body), 0x12U, slot);
    }

    qmi_msg_t resp, ind;
    int got_r = 0, got_i = 0;
    if (qmi_transact(fd, node, port, set_txn, PDC_SET_SELECTED_CONFIG,
                     body, (uint16_t)off, 1, 1, (uint32_t)set_txn,
                     8000, &resp, &got_r, &ind, &got_i) < 0 || !got_r) {
        return (switch_step_res_t){0, "SET_SELECTED_CONFIG request failed or timed out",
                                   "set_selected_config", -1, errno};
    }
    int rerr = resp_qmi_error(&resp);
    if (rerr != 0) {
        return (switch_step_res_t){0, "SET_SELECTED_CONFIG response rejected",
                                   "set_selected_config_resp", rerr, 0};
    }
    if (!got_i) {
        return (switch_step_res_t){0, "SET_SELECTED_CONFIG indication timed out",
                                   "set_selected_config_ind", -1, ETIMEDOUT};
    }
    int ierr = ind_qmi_error(&ind);
    if (ierr != 0) {
        return (switch_step_res_t){0, "SET_SELECTED_CONFIG indication failed",
                                   "set_selected_config_ind", ierr, 0};
    }
    return (switch_step_res_t){1, NULL, NULL, 0, 0};
}

static switch_step_res_t pdc_activate(int fd, uint32_t node, uint32_t port,
                                      uint16_t *txn, uint32_t sub,
                                      int include_slot, uint32_t slot) {
    uint8_t body[64];
    uint16_t act_txn = (*txn)++;
    size_t off = 0;
    off = tlv_append_u32(body, off, sizeof(body), 0x01U, PDC_CONFIG_TYPE_SW);
    off = tlv_append_u32(body, off, sizeof(body), 0x10U, (uint32_t)act_txn);
    off = tlv_append_u32(body, off, sizeof(body), 0x11U, PDC_ACTIVATION_REGULAR);
    off = tlv_append_u32(body, off, sizeof(body), 0x12U, sub);
    if (include_slot) {
        off = tlv_append_u32(body, off, sizeof(body), 0x13U, slot);
    }

    qmi_msg_t resp, ind;
    int got_r = 0, got_i = 0;
    if (qmi_transact(fd, node, port, act_txn, PDC_ACTIVATE_CONFIG,
                     body, (uint16_t)off, 1, 1, (uint32_t)act_txn,
                     8000, &resp, &got_r, &ind, &got_i) < 0 || !got_r) {
        return (switch_step_res_t){0, "ACTIVATE_CONFIG request failed or timed out",
                                   "activate_config", -1, errno};
    }
    int rerr = resp_qmi_error(&resp);
    if (rerr != 0) {
        return (switch_step_res_t){0, "ACTIVATE_CONFIG response rejected",
                                   "activate_config_resp", rerr, 0};
    }
    if (!got_i) {
        return (switch_step_res_t){0, "ACTIVATE_CONFIG indication timed out",
                                   "activate_config_ind", -1, ETIMEDOUT};
    }
    int ierr = ind_qmi_error(&ind);
    if (ierr != 0) {
        return (switch_step_res_t){0, "ACTIVATE_CONFIG indication failed",
                                   "activate_config_ind", ierr, 0};
    }
    return (switch_step_res_t){1, NULL, NULL, 0, 0};
}

static int cmd_switch(const char *sub_arg, const char *hex_id) {
    /* Strict pre-validation before touching QRTR */
    uint32_t sub = 0;
    if (!sub_arg || (strcmp(sub_arg, "0") != 0 && strcmp(sub_arg, "1") != 0)) {
        json_fail("Subscription index must be 0 or 1", "validate", -1, EINVAL);
        return 2;
    }
    sub = (uint32_t)(sub_arg[0] - '0');

    uint8_t cid[MAX_CONFIG_ID_LEN];
    size_t cid_len = 0;
    if (parse_hex_id(hex_id, cid, &cid_len) < 0) {
        json_fail("Invalid config hex ID (expected even-length 2..248 hex chars)",
                  "validate", -1, EINVAL);
        return 2;
    }

    int fd = -1;
    uint32_t node = 0, port = 0;
    if (qrtr_open_and_lookup(QMI_SVC_PDC, &fd, &node, &port, 1500) < 0) {
        json_fail("Failed to locate QMI_PDC service", "lookup", -1, errno);
        return 1;
    }

    uint16_t txn = 1;
    pdc_profile_t target_info;
    int info_err = 0;
    if (pdc_get_info(fd, node, port, &txn, PDC_CONFIG_TYPE_SW,
                     cid, (uint8_t)cid_len, &target_info, &info_err) < 0) {
        close(fd);
        json_fail("Target config ID not found in modem storage",
                  "get_config_info", info_err, 0);
        return 1;
    }

    /* Attempt 1: explicit sub + slot */
    switch_step_res_t res = pdc_set_selected(fd, node, port, &txn, sub, 1, sub, cid, cid_len);
    if (res.ok) {
        res = pdc_activate(fd, node, port, &txn, sub, 1, sub);
        if (!res.ok && res.qmi_err == 0x001A &&
            pdc_is_active_id(fd, node, port, &txn, sub, cid, cid_len) == 1) {
            res.ok = 1;
        }
        /* Fallback A: retry ACTIVATE_CONFIG omitting slot_id (0x13) for single-SIM slot!=sub */
        if (!res.ok) {
            switch_step_res_t res_a = pdc_activate(fd, node, port, &txn, sub, 0, 0);
            if (res_a.ok || (res_a.qmi_err == 0x001A &&
                pdc_is_active_id(fd, node, port, &txn, sub, cid, cid_len) == 1)) {
                res.ok = 1;
            }
        }
    }

    /* Fallback B: retry full SET_SELECTED + ACTIVATE omitting slot_id TLV */
    if (!res.ok) {
        switch_step_res_t res_b = pdc_set_selected(fd, node, port, &txn, sub, 0, 0, cid, cid_len);
        if (res_b.ok) {
            res_b = pdc_activate(fd, node, port, &txn, sub, 0, 0);
            if (!res_b.ok && res_b.qmi_err == 0x001A &&
                pdc_is_active_id(fd, node, port, &txn, sub, cid, cid_len) == 1) {
                res_b.ok = 1;
            }
        }
        if (res_b.ok) {
            res = res_b;
        }
    }

    /* Fallback C: retry SET_SELECTED + ACTIVATE on swapped physical slot (single-SIM in slot 2) */
    if (!res.ok) {
        uint32_t other_slot = sub ^ 1U;
        switch_step_res_t res_c = pdc_set_selected(fd, node, port, &txn, sub, 1, other_slot, cid, cid_len);
        if (res_c.ok) {
            res_c = pdc_activate(fd, node, port, &txn, sub, 1, other_slot);
            if (!res_c.ok && res_c.qmi_err == 0x001A &&
                pdc_is_active_id(fd, node, port, &txn, sub, cid, cid_len) == 1) {
                res_c.ok = 1;
            }
        }
        if (res_c.ok) {
            res = res_c;
        }
    }

    if (!res.ok) {
        close(fd);
        json_fail(res.msg, res.stage, res.qmi_err, res.sys_errno);
        return 1;
    }

    printf("{\"ok\":true,\"sub\":%u,\"slot\":%u,\"activated\":", sub, sub);
    print_profile_json(&target_info, 1);
    fputs("}\n", stdout);

    close(fd);
    return 0;
}

/* ---- Native MBN Scanner (read-only, zero fork/exec) ---- */

#define MBN_MAX_SINGLE_BYTES   (8U * 1024U * 1024U)
#define MBN_MAX_DEPTH          16
#define MBN_HASH_CAP           4096U
#define MBN_DIR_HASH_CAP       8192U
#define MBN_STDOUT_BUF_SIZE    (256U * 1024U)

typedef struct {
    uint8_t used;
    dev_t   dev;
    ino_t   ino;
} mbn_dir_slot_t;

typedef struct {
    char *keys[MBN_HASH_CAP];
    mbn_dir_slot_t dirs[MBN_DIR_HASH_CAP];
    uint8_t *file_buf;
    size_t file_cap;
} mbn_scan_ctx_t;

static uint32_t fnv1a_hash(const char *s) {
    uint32_t h = 2166136261U;
    for (const unsigned char *p = (const unsigned char *)s; *p; p++) {
        h ^= (uint32_t)(*p);
        h *= 16777619U;
    }
    return h;
}

static const char *mbn_dedup_key(const char *full_path) {
    const char *m = strstr(full_path, "/mcfg_sw/generic/");
    if (m) return m + 17;
    m = strstr(full_path, "/mcfg_sw/");
    if (m) return m + 9;
    return full_path;
}

static int mbn_seen_has(const mbn_scan_ctx_t *ctx, const char *key) {
    uint32_t idx = fnv1a_hash(key) & (MBN_HASH_CAP - 1U);
    for (size_t probe = 0; probe < MBN_HASH_CAP; probe++) {
        uint32_t slot = (idx + (uint32_t)probe) & (MBN_HASH_CAP - 1U);
        if (!ctx->keys[slot]) {
            return 0;
        }
        if (strcmp(ctx->keys[slot], key) == 0) {
            return 1;
        }
    }
    return 0;
}

/* Returns 1 if newly inserted, 0 if already seen or table full/oom. */
static int mbn_seen_add(mbn_scan_ctx_t *ctx, const char *key) {
    uint32_t idx = fnv1a_hash(key) & (MBN_HASH_CAP - 1U);
    for (size_t probe = 0; probe < MBN_HASH_CAP; probe++) {
        uint32_t slot = (idx + (uint32_t)probe) & (MBN_HASH_CAP - 1U);
        if (!ctx->keys[slot]) {
            size_t len = strlen(key);
            char *dup = malloc(len + 1U);
            if (!dup) return 0;
            memcpy(dup, key, len + 1U);
            ctx->keys[slot] = dup;
            return 1;
        }
        if (strcmp(ctx->keys[slot], key) == 0) {
            return 0;
        }
    }
    return 0;
}

static int mbn_dir_visited(mbn_scan_ctx_t *ctx, dev_t dev, ino_t ino) {
    uint64_t mix = ((uint64_t)dev * 11400714819323198485ULL) ^ ((uint64_t)ino * 14029467366897019727ULL);
    uint32_t idx = (uint32_t)((mix ^ (mix >> 32)) & (MBN_DIR_HASH_CAP - 1U));
    for (size_t probe = 0; probe < MBN_DIR_HASH_CAP; probe++) {
        uint32_t slot = (idx + (uint32_t)probe) & (MBN_DIR_HASH_CAP - 1U);
        if (!ctx->dirs[slot].used) {
            ctx->dirs[slot].used = 1U;
            ctx->dirs[slot].dev = dev;
            ctx->dirs[slot].ino = ino;
            return 0;
        }
        if (ctx->dirs[slot].dev == dev && ctx->dirs[slot].ino == ino) {
            return 1;
        }
    }
    return 0;
}

static void mbn_emit_file(mbn_scan_ctx_t *ctx, const char *full_path, size_t file_size) {
    if (file_size == 0U || file_size > MBN_MAX_SINGLE_BYTES) return;
    const char *key = mbn_dedup_key(full_path);
    if (mbn_seen_has(ctx, key)) return;

    if (file_size > ctx->file_cap) {
        uint8_t *nb = realloc(ctx->file_buf, file_size);
        if (!nb) return;
        ctx->file_buf = nb;
        ctx->file_cap = file_size;
    }

    FILE *fp = fopen(full_path, "rb");
    if (!fp) return;

    size_t total_read = 0U;
    while (total_read < file_size) {
        size_t n = fread(ctx->file_buf + total_read, 1U, file_size - total_read, fp);
        if (n == 0U) break;
        total_read += n;
    }
    fclose(fp);

    if (total_read == 0U) return;
    if (!mbn_seen_add(ctx, key)) return;

    fprintf(stdout, "===MBN===\n%s\n%zu\n", full_path, total_read);
    fwrite(ctx->file_buf, 1U, total_read, stdout);
}

static void mbn_walk_dir(mbn_scan_ctx_t *ctx, const char *dir_path, int depth) {
    if (depth > MBN_MAX_DEPTH) return;

    struct stat dst;
    if (stat(dir_path, &dst) != 0 || !S_ISDIR(dst.st_mode)) return;
    if (mbn_dir_visited(ctx, dst.st_dev, dst.st_ino)) return;

    DIR *d = opendir(dir_path);
    if (!d) return;

    char child_path[PATH_MAX];
    struct dirent *ent;
    while ((ent = readdir(d)) != NULL) {
        const char *name = ent->d_name;
        if (name[0] == '.' && (name[1] == '\0' || (name[1] == '.' && name[2] == '\0'))) {
            continue;
        }

        int plen = snprintf(child_path, sizeof(child_path), "%s/%s", dir_path, name);
        if (plen < 0 || (size_t)plen >= sizeof(child_path)) {
            continue;
        }

        if (strcmp(name, "mcfg_sw.mbn") == 0) {
            struct stat fst;
            if (stat(child_path, &fst) == 0 && S_ISREG(fst.st_mode) &&
                fst.st_size > 0 && (uint64_t)fst.st_size <= MBN_MAX_SINGLE_BYTES) {
                mbn_emit_file(ctx, child_path, (size_t)fst.st_size);
            }
            continue;
        }

        if (ent->d_type == DT_DIR || ent->d_type == DT_LNK || ent->d_type == DT_UNKNOWN) {
            struct stat cst;
            if (stat(child_path, &cst) == 0 && S_ISDIR(cst.st_mode)) {
                mbn_walk_dir(ctx, child_path, depth + 1);
            }
        }
    }
    closedir(d);
}

static int cmd_scan_mbns(int argc, char **argv) {
    static const char *const default_roots[] = {
        "/vendor/modem_firmware",
        "/vendor/firmware_mnt",
        "/firmware",
        "/odm/modem_firmware",
        "/data/vendor/mbnconfig"
    };

    const char *const *roots = default_roots;
    size_t root_count = sizeof(default_roots) / sizeof(default_roots[0]);
    if (argc > 2) {
        roots = (const char *const *)(argv + 2);
        root_count = (size_t)(argc - 2);
    }

    char *out_buf = malloc(MBN_STDOUT_BUF_SIZE);
    if (out_buf) {
        setvbuf(stdout, out_buf, _IOFBF, MBN_STDOUT_BUF_SIZE);
    }

    mbn_scan_ctx_t *ctx = calloc(1U, sizeof(mbn_scan_ctx_t));
    if (!ctx) {
        free(out_buf);
        return 1;
    }

    char *seen_roots[64];
    size_t seen_root_count = 0U;

    for (size_t i = 0; i < root_count; i++) {
        char *rp = realpath(roots[i], NULL);
        if (!rp) continue;

        int dup_root = 0;
        for (size_t j = 0; j < seen_root_count; j++) {
            if (strcmp(seen_roots[j], rp) == 0) {
                dup_root = 1;
                break;
            }
        }
        if (dup_root) {
            free(rp);
            continue;
        }
        if (seen_root_count < 64U) {
            seen_roots[seen_root_count++] = rp;
            mbn_walk_dir(ctx, rp, 0);
        } else {
            mbn_walk_dir(ctx, rp, 0);
            free(rp);
        }
    }

    fflush(stdout);

    for (size_t j = 0; j < seen_root_count; j++) {
        free(seen_roots[j]);
    }
    for (size_t i = 0; i < MBN_HASH_CAP; i++) {
        free(ctx->keys[i]);
    }
    free(ctx->file_buf);
    free(ctx);
    if (out_buf) {
        setvbuf(stdout, NULL, _IONBF, 0);
        free(out_buf);
    }
    return 0;
}

int main(int argc, char **argv) {
    if (argc < 2) {
        json_fail("Usage: libqmi_helper.so <probe|active|list|nas|dms|telemetry|scan-mbns|switch <sub:0|1> <hex_id>>",
                  "args", -1, EINVAL);
        return 2;
    }

    const char *cmd = argv[1];
    if (strcmp(cmd, "probe") == 0) {
        return cmd_probe();
    }
    if (strcmp(cmd, "active") == 0) {
        return cmd_active();
    }
    if (strcmp(cmd, "list") == 0) {
        return cmd_list();
    }
    if (strcmp(cmd, "nas") == 0) {
        return cmd_nas();
    }
    if (strcmp(cmd, "dms") == 0) {
        return cmd_dms();
    }
    if (strcmp(cmd, "telemetry") == 0) {
        return cmd_telemetry();
    }
    if (strcmp(cmd, "scan-mbns") == 0) {
        return cmd_scan_mbns(argc, argv);
    }
    if (strcmp(cmd, "switch") == 0) {
        if (argc != 4) {
            json_fail("Usage: libqmi_helper.so switch <sub:0|1> <hex_id>",
                      "args", -1, EINVAL);
            return 2;
        }
        return cmd_switch(argv[2], argv[3]);
    }

    json_fail("Unknown command (expected probe, active, list, nas, dms, telemetry, scan-mbns, switch)",
              "args", -1, EINVAL);
    return 2;
}
