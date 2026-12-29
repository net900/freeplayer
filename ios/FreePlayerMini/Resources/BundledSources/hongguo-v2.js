/* Hongguo SourceProtocol V2 source: identity, catalog, playback plan. */
var __FP_SOURCE_V2 = (function () {
'use strict';
var M_SBOX=["fa7d086b9c59b34b045f39d0384a91990067a6209ff54d827326eedf18668333800319fbd9feaeaaa9b052c60bf379254e78b436ac5d1a279e88dbbd3c63ec4915c1301fdcb856d46ccdca0943c835a3ef1ef496d2fc0e727b9484d1ea455a62023fd31281342bdd7ee628f2a54613013b21f66137292a0ded8cafbf9d5cbb24760f75e45389e1988db19a65704f544c58ab6e6f8b23c407110cbacfa0a48ed8053d14b2da74c3d7e7bed67fde48163e8590a155b7774222c986502e17f964312c9bf16d1c4468e3e9a89397cb3257ebe5716aadc0ccc7c5fd601da22d47a7e251695e7ace0a41b6958ff7b987e03a06108ab5f85bd5f0bc92ff7c2fc2e81b40","ec1bdabdba98910cb22b83413467fb0ad876b546055961237590872ae350154cacb179ebaee595470468f0863d518b0fca8ee4b94ef21282bc0ed5f7ef2825cf5b5de96a5502e133be93e7f5ad9d3e3924a8e2fa1757d07a0d0830d6b8a38dfd079ac41e6e226497d21db0bf45663f6cdddb2780a711dca6c552f8c0b6c85c0073607ba01913aac935484bd3a4cd9f99f3104440547e29f4061fa2aba12f3cf6af856236217f5edf201ab3b4e6ff72848f6526945a77ea4378c74acc2c146bc6e87453fcd41cce317003188c96383289f13a5fd7f9a969b7633758c23bc371cb9e92018a0b4d889bbb4f6d6fe0fea549de561609ed9cc12dee817dd97cd12e42","5b4dc1a65dea44fd454e1ba13fd189e17d2faadbabad59cbb1ce9a28c9e0f670394ad7ff30f5ddbc573b118db2ee00b6e61a5a7cf9dec4cd2e80bbb94ca59f8408c66f426cf027e78b3a9c51fb6721754131a7ca20432ab7bfd97af2b5f88c2c23834f8f60a004133714e301c563665c7481df58bd68903dd2b334f419933229d649ae0d4bd8079eac1e2d0b40b872ba761071a8e4561d48fee5c24791da87269d1f886bc098be25099733a385165e7fdc6e54e9f7a9c8e8c377d0822bec02628a920e3eb00f05f3f19678388636183c24cf0ab453cc6165a4c794d5157e6def792235126a8e5206557b46645095e20cedd31703a29b99eb1cfcafd47369fa5f","f72c1ebfc8e1f39f76807148aa94ad64fb89c660c332b34dd2e044dd5fa8b1c7682334c96d127fb7eb15bea9d17893a00c92a4d747e38ac270ab26419a79a7d814858fc06f56d08c11b92e3ce29dcf0ede035d463ecd38430f335ad91a656c223bfc30a688ea37a2b48d8e519cd640eef9f884f4ae97e9ca0a456757042f835cd5c5c482b6a391981f4aac96816ecb1b0908af1895497d54edfa16313adab866f5a5f1fe10010674cc63df7c2825f6ceb24f8be5bc8769bb8621070036e70b50599b1ce862581961f2bd275eba1de699423d0d2ab5dc5b29f02d4c537b6a734e3f75ff4ba1351755723920d3b0fdef02ec777ee42bdb90c1059e7ad4526b2413"];
var M_PERM=["01000203","02000301","00010302","01000203"];
var M_T2=["00090e0b040d02070801060f0c050a03","00090e0f040d0207080106030c050a0b","00090e07040d020b080106030c050a0f","00090e0b040d02070801060f0c050a03"];
var M_KEY=["2d0431bcaa33ab47e8ae19cfa6c0592e5c90487ff6a3e3381e0dfaf7b8cda3d96c2228b69a81cb8e848c31793c4192a0","b79c0ef430ab940f723626873c5866667ff86a1b4f53fe143d65d893013dbef56a93f60025c0081418a5d08719986e72","725c71bff56beb44b7f659ccf998192d89929f437cf97407cb0f2dcb329734e6836bcd19ff92b91e349d94d5060aa033","ae7babb4294c314f6bd183c725bfc326dc93d4a6f5dfe5e99e0e662ebbb1a5080b92a2a6fe4d474f60432161dbf28469"];
var M_TEMPLATE="0a10f7e85ffad7d7dc3bd62ac87057cf6118100618a89efcae162204383636322a0f383135323130363037393439303137320a313538383039333232383a08372e312e332e333242147630342e30362e30342d6d6c2d616e64726f6964488090b0405208400100000000000060e285aeaf0d6a14d89d0ce335cf761a29b705236b2b13999cd793557206cde1e053684c7a0f08de01101418bee154288eb8e1af04820119415859514f53366e326d3630783166565a4849724833696f6c8801e285aeaf0d9a0120ff678e423dce4cc323522d7e2ab94310787658487eb363ff0d125c65fb8b56daa201046e6f6e65a801f004ba01d30208d801108edcc68b011888dcc68b01280e32137630342e30362e30342e30332d6275676669783892b901628f02080210041a0438363632220f3831353231303630373934393031372a1941693673764f3350797277444f55536d4f365a6352657378753208216e6f7065726d2138efc06c40efc06c480650efc06c5a08216e6f7473657421620f417369612f5368616e676861692c386a057a685f434e70088501fc3f7f438d010e580e429501b0ea5d409d01b0ea5d40a501ed2c7f43ad01a7b32842b201023136b80152c00148c801f6a7a1bfcd64d001f6a7a1bfcd64d801f6a7a1bfcd64e001faa7a1bfcd64e80101f2010a32353035335254343743fa01055265646d6982020a323530353352543437438a020a323530353352543437439202065869616f6d699a02055265646d69a202055265646d69b0023e6a0b08e285aeaf0d10032090037208372e312e332e3332c2017d7b22636d72223a31363737373231362c22636d7232223a31363737373231362c22756e5f68223a313837393139343034302c2276706e223a302c226b64223a302c22666b64223a333637323531383937322c227064223a2d313837323537333234372c2264796e223a22222c22646f223a302c22746b223a747275657d";
var M_PREFIX="4001000000000000";
var M_KEY32="8ebdfa3806ecc5cee79423e6029ed82540bc2218bb7eaef71cb691f7aa8aa2f5";
var M_KEY20="03000000f7e85ffad7d7dc3bd62ac87057cf6118";
var M_AESIV="1fe109a4125283f418de9e051a969e12";
var M_DATK=[0xebb64faf,0x7aadcc2,0xcf3187bf,0xe01138ff,0x6d0bfcff,0x5a30a3be,0xb41ad638,0x34180eb8,0xf233eb6f,0xb1a584cc,0xccc30dc7,0x47d1db51,0xd55653de,0x70a84fa1,0x57473c12,0xf76f0288,0x2c077f0a,0xda0dcad0,0xfbb86f6c,0xfdc4cf00,0x688a020d,0xe676c6a6,0x8cd6338b,0x1a3c8d0e,0xcce8b06b,0x6ad0ed0b,0xa0522717,0xdc71ac83,0x2285db71,0xd5b4dda6,0x736f8650,0x6560306c,0x617ce2a6,0xe423417e,0xa40e143,0x544e4032,0x88dffb2a,0x716c1ae0,0x4c467a88,0x5b23bb3,0xe1d0b866,0xbaa3dcb8,0xae3374d3,0xc3381a50,0x1702f75b,0xfe6da368,0xf0b4cf48,0x4e0ffbb8,0x72aad10d,0x26c53a3d,0xf2bce0f6,0xb4557581,0x4a257fdd,0x8c3182a2,0xab0b3b86,0x3d5dfb14,0x4f103634,0xd37b52d7,0x444eff16,0xeb0a33d1,0x6ca86f6e,0x284ba7,0x8387cfa,0x5fb37586];
var M_CONST8=[0x7aba4fc8,0x67166507,0x6403fa00,0x340f512f,0x3aab4d10,0xb31d643a,0xab4fabed,0x804b3850];
var M_SELC=[0xc4a78580,0xb3c0fd39,0xc58c5686,0xc9aa3ba7,0xf5a7adf2,0x963c2ed1];
var M_SELPARAMS=[{c:101,i:[5,7,6,3,2,1,0,5,4,3]},{c:96,i:[0,6,7,5,3,2,1,5,4,4]},{c:96,i:[7,6,2,1,4,0,5,4,3,5]},{c:99,i:[3,6,2,4,5,1,0,0,7,6]},{c:96,i:[0,5,6,7,3,1,2,5,4,4]},{c:100,i:[2,0,3,5,4,6,7,2,1,5]}];
var M_DATK2=[0xa7aefe20,0x7149f1d6,0x47e4ca07,0xe9b58f67,0x93b924de,0xc614d0f5,0x38afe0ef,0xb2bbad73,0xe24444c3,0x9d3aec9b,0xdf7b37e4,0xd8b16d40,0xf8ac31b8,0x76b9a90b,0x31d833ee,0x953fce64,0x353595a4,0x4609c13b,0x36925008,0x8c6d0925,0x5df5c177,0x1cfbf52b,0x8a4fa7f0,0x114ca35e,0x8193f984,0x7a7a8733,0x316ab4d5,0x3c20cfc9,0xa6d84453,0x3a18500c,0x798ec47a,0x97a76b28,0x66c4ff96,0x51716443,0xdd2fc3b,0xb5696da7,0xbbeb3ac5,0x5c53d204,0xd32608ce,0x7279b9ec,0xf4188ecf,0xf7d793db,0x332cc491,0xab76ae15,0x9bebe727,0x18a01384,0x5be9f8a7,0x5f90a754,0x39b663c0,0x36673c83,0x7c92f514,0x9d7d94d7,0xe2e8d9aa,0x5f7e9ea9,0x7abd4551,0x569e05da,0x40a25632,0x3df5a9a5,0xbab37d80,0x454286dc,0x3f5d4e78,0x3d7b75d,0xb1fe4af7,0xa5ab26a3];
var M_CONST2=[0x79e0f2fb,0xc8b52570,0xebc2f8cd,0x7c104d93,0x19be4866,0xe85986b4,0xe19b326e,0x71d1d7d4];
var M_T2VALS=[0x8980f29b,0xeb549c7f,0xb08726db,0xd40cb5e6,0xe8f559e4];
var M_ROT2=[[7,12,17,22,7,12,17,22,7,12,17,22,7,12,17,22],[5,9,14,20,5,9,14,20,5,9,14,20,5,9,14,20],[4,11,16,23,4,11,16,23,4,11,16,23,4,11,16,23],[6,10,15,21,6,10,15,21,6,10,15,21,6,10,15,21]];
var M_PROG="0f0704000908030a060b050d0e010c020f05080c0009020103070e060b0a0d04060500070c000a04080f010b0d09020e060b02050403080101070a000d0c090e0d070e0f0b0208030c0509010004060a0d0902060f0b0a040807000c0503010e0c090f07060f030e020d0405010b0a000c050a090e0802040407030f01060b000b0f0408020a0700090d06010e03050c0b060a0508020c03070f0e090d0001040906080f050800040a0b030d01020c0e090d0c0604070a03030f00080105020e01000d0f090a0b0e0402080703060c0501080a0c0f0905060b000304020e070d04080f000c0f0e0d0a01060207090503040205080d0b0a0606000e0f070c09030a08040f000b01060d0c0709030e05020a070b050f00020e0108030d0c0609040d070f08050f06040b0a0e0c090002030d0c020704010b0e0e08060f09050003";
function hex(b) { var s = '', i; for (i = 0; i < b.length; i++) s += (b[i] < 16 ? '0' : '') + b[i].toString(16); return s; }
function unhex(s) { var o = [], i; for (i = 0; i < s.length; i += 2) o.push(parseInt(s.substr(i, 2), 16)); return o; }
function utf8(s) {
    var out = [], i, c, d, cp;
    for (i = 0; i < s.length; i++) {
        c = s.charCodeAt(i);
        if (c < 0x80) out.push(c);
        else if (c < 0x800) { out.push(0xc0 | (c >> 6), 0x80 | (c & 63)); }
        else if (c >= 0xd800 && c <= 0xdbff && i + 1 < s.length) {
            d = s.charCodeAt(++i);
            if (d >= 0xdc00 && d <= 0xdfff) {
                cp = 0x10000 + ((c - 0xd800) << 10) + (d - 0xdc00);
                out.push(0xf0 | (cp >> 18), 0x80 | ((cp >> 12) & 63), 0x80 | ((cp >> 6) & 63), 0x80 | (cp & 63));
            } else { out.push(0xe0 | (c >> 12), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63)); }
        } else { out.push(0xe0 | (c >> 12), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63)); }
    }
    return out;
}
var B64 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
function b64(bytes) {
    var out = '', i, n, a, b, c;
    for (i = 0; i < bytes.length; i += 3) {
        a = bytes[i]; b = i + 1 < bytes.length ? bytes[i + 1] : 0; c = i + 2 < bytes.length ? bytes[i + 2] : 0;
        n = (a << 16) | (b << 8) | c;
        out += B64.charAt((n >> 18) & 63) + B64.charAt((n >> 12) & 63) + (i + 1 < bytes.length ? B64.charAt((n >> 6) & 63) : '=') + (i + 2 < bytes.length ? B64.charAt(n & 63) : '=');
    }
    return out;
}
function b64dec(s) {
    var out = [], i, n = 0, bits = 0, v;
    s = s.replace(/[^A-Za-z0-9+/=]/g, '');
    for (i = 0; i < s.length; i++) {
        v = B64.indexOf(s.charAt(i));
        if (v < 0 || s.charAt(i) === '=') continue;
        n = (n << 6) | v; bits += 6;
        if (bits >= 8) { bits -= 8; out.push((n >> bits) & 255); }
    }
    return out;
}

/* ---------------------------------------------------------------- MD5 */
var MD5_S = [7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
    5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
    4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
    6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21];
var MD5_K = [];
(function () { var i; for (i = 0; i < 64; i++) MD5_K[i] = Math.floor(Math.abs(Math.sin(i + 1)) * 4294967296) >>> 0; }());
function md5(data) {
    var msg = data.slice(), bitLen = data.length * 8, i, j;
    var lb = [], t;
    msg.push(0x80);
    while (msg.length % 64 !== 56) msg.push(0);
    for (i = 0; i < 8; i++) { t = Math.floor(bitLen / Math.pow(2, 8 * i)) & 255; msg.push(t); }
    var h0 = 0x67452301, h1 = 0xefcdab89, h2 = 0x98badcfe, h3 = 0x10325476;
    for (i = 0; i < msg.length; i += 64) {
        var M = [], s, a = h0, b = h1, c = h2, d = h3, f, g, tmp;
        for (j = 0; j < 16; j++) M[j] = (msg[i + j * 4]) | (msg[i + j * 4 + 1] << 8) | (msg[i + j * 4 + 2] << 16) | (msg[i + j * 4 + 3] << 24);
        for (j = 0; j < 64; j++) {
            if (j < 16) { f = (b & c) | ((~b) & d); g = j; }
            else if (j < 32) { f = (d & b) | ((~d) & c); g = (5 * j + 1) & 15; }
            else if (j < 48) { f = b ^ c ^ d; g = (3 * j + 5) & 15; }
            else { f = c ^ (b | (~d)); g = (7 * j) & 15; }
            tmp = d; d = c; c = b;
            s = (a + f + MD5_K[j] + M[g]) >>> 0;
            b = (b + ((s << MD5_S[j]) | (s >>> (32 - MD5_S[j])))) >>> 0;
            a = tmp;
        }
        h0 = (h0 + a) >>> 0; h1 = (h1 + b) >>> 0; h2 = (h2 + c) >>> 0; h3 = (h3 + d) >>> 0;
    }
    var out = [];
    for (i = 0; i < 4; i++) { var v = [h0, h1, h2, h3][i]; out.push(v & 255, (v >>> 8) & 255, (v >>> 16) & 255, (v >>> 24) & 255); }
    return out;
}

/* ---------------------------------------------------------------- SHA-512 */
var SHA512_K_HEX = (
    '428a2f98d728ae22' + '7137449123ef65cd' + 'b5c0fbcfec4d3b2f' + 'e9b5dba58189dbbc' +
    '3956c25bf348b538' + '59f111f1b605d019' + '923f82a4af194f9b' + 'ab1c5ed5da6d8118' +
    'd807aa98a3030242' + '12835b0145706fbe' + '243185be4ee4b28c' + '550c7dc3d5ffb4e2' +
    '72be5d74f27b896f' + '80deb1fe3b1696b1' + '9bdc06a725c71235' + 'c19bf174cf692694' +
    'e49b69c19ef14ad2' + 'efbe4786384f25e3' + '0fc19dc68b8cd5b5' + '240ca1cc77ac9c65' +
    '2de92c6f592b0275' + '4a7484aa6ea6e483' + '5cb0a9dcbd41fbd4' + '76f988da831153b5' +
    '983e5152ee66dfab' + 'a831c66d2db43210' + 'b00327c898fb213f' + 'bf597fc7beef0ee4' +
    'c6e00bf33da88fc2' + 'd5a79147930aa725' + '06ca6351e003826f' + '142929670a0e6e70' +
    '27b70a8546d22ffc' + '2e1b21385c26c926' + '4d2c6dfc5ac42aed' + '53380d139d95b3df' +
    '650a73548baf63de' + '766a0abb3c77b2a8' + '81c2c92e47edaee6' + '92722c851482353b' +
    'a2bfe8a14cf10364' + 'a81a664bbc423001' + 'c24b8b70d0f89791' + 'c76c51a30654be30' +
    'd192e819d6ef5218' + 'd69906245565a910' + 'f40e35855771202a' + '106aa07032bbd1b8' +
    '19a4c116b8d2d0c8' + '1e376c085141ab53' + '2748774cdf8eeb99' + '34b0bcb5e19b48a8' +
    '391c0cb3c5c95a63' + '4ed8aa4ae3418acb' + '5b9cca4f7763e373' + '682e6ff3d6b2b8a3' +
    '748f82ee5defb2fc' + '78a5636f43172f60' + '84c87814a1f0ab72' + '8cc702081a6439ec' +
    '90befffa23631e28' + 'a4506cebde82bde9' + 'bef9a3f7b2c67915' + 'c67178f2e372532b' +
    'ca273eceea26619c' + 'd186b8c721c0c207' + 'eada7dd6cde0eb1e' + 'f57d4f7fee6ed178' +
    '06f067aa72176fba' + '0a637dc5a2c898a6' + '113f9804bef90dae' + '1b710b35131c471b' +
    '28db77f523047d84' + '32caab7b40c72493' + '3c9ebe0a15c9bebc' + '431d67c49c100d4c' +
    '4cc5d4becb3e42b6' + '597f299cfc657e2a' + '5fcb6fab3ad6faec' + '6c44198c4a475817');
var SHA512_K = [];
(function () { var i; for (i = 0; i < 80; i++) SHA512_K[i] = [parseInt(SHA512_K_HEX.substr(i * 16, 8), 16) >>> 0, parseInt(SHA512_K_HEX.substr(i * 16 + 8, 8), 16) >>> 0]; }());
function p_add(a, b) { var s = a[1] + b[1], lo = s >>> 0, hi = (a[0] + b[0] + (s > 0xffffffff ? 1 : 0)) >>> 0; return [hi, lo]; }
function p_addn(a, n) { var s = a[1] + n, lo = s >>> 0, hi = (a[0] + (s > 0xffffffff ? 1 : 0)) >>> 0; return [hi, lo]; }
function p_rotr(a, n) {
    n %= 64;
    if (n === 0) return [a[0], a[1]];
    if (n === 32) return [a[1], a[0]];
    if (n < 32) return [((a[0] >>> n) | (a[1] << (32 - n))) >>> 0, ((a[1] >>> n) | (a[0] << (32 - n))) >>> 0];
    n -= 32;
    return [((a[1] >>> n) | (a[0] << (32 - n))) >>> 0, ((a[0] >>> n) | (a[1] << (32 - n))) >>> 0];
}
function p_shr(a, n) {
    n %= 64;
    if (n === 0) return [a[0], a[1]];
    if (n < 32) return [a[0] >>> n, ((a[1] >>> n) | (a[0] << (32 - n))) >>> 0];
    return [0, a[0] >>> (n - 32)];
}
function p_xor(a, b) { return [(a[0] ^ b[0]) >>> 0, (a[1] ^ b[1]) >>> 0]; }
function p_and(a, b) { return [(a[0] & b[0]) >>> 0, (a[1] & b[1]) >>> 0]; }
function p_not(a) { return [(~a[0]) >>> 0, (~a[1]) >>> 0]; }
function sha512(data) {
    var msg = data.slice(), bitLen = data.length * 8, i, j, t;
    msg.push(0x80);
    while (msg.length % 128 !== 112) msg.push(0);
    for (i = 0; i < 12; i++) msg.push(0);
    for (i = 3; i >= 0; i--) msg.push(Math.floor(bitLen / Math.pow(2, 8 * i)) & 255);
    var H = [[0x6a09e667, 0xf3bcc908], [0xbb67ae85, 0x84caa73b], [0x3c6ef372, 0xfe94f82b], [0xa54ff53a, 0x5f1d36f1],
        [0x510e527f, 0xade682d1], [0x9b05688c, 0x2b3e6c1f], [0x1f83d9ab, 0xfb41bd6b], [0x5be0cd19, 0x137e2179]];
    for (i = 0; i < msg.length; i += 128) {
        var W = [], a, b, c, d, e, f, g, h, S0, S1, ch, maj, t1, t2;
        for (j = 0; j < 16; j++) {
            W[j] = [
                (msg[i + j * 8] << 24) | (msg[i + j * 8 + 1] << 16) | (msg[i + j * 8 + 2] << 8) | msg[i + j * 8 + 3],
                (msg[i + j * 8 + 4] << 24) | (msg[i + j * 8 + 5] << 16) | (msg[i + j * 8 + 6] << 8) | msg[i + j * 8 + 7]
            ];
            W[j] = [W[j][0] >>> 0, W[j][1] >>> 0];
        }
        for (j = 16; j < 80; j++) {
            var s0 = p_xor(p_xor(p_rotr(W[j - 15], 1), p_rotr(W[j - 15], 8)), p_shr(W[j - 15], 7));
            var s1 = p_xor(p_xor(p_rotr(W[j - 2], 19), p_rotr(W[j - 2], 61)), p_shr(W[j - 2], 6));
            W[j] = p_add(p_add(p_add(W[j - 16], s0), W[j - 7]), s1);
        }
        a = H[0]; b = H[1]; c = H[2]; d = H[3]; e = H[4]; f = H[5]; g = H[6]; h = H[7];
        for (j = 0; j < 80; j++) {
            S1 = p_xor(p_xor(p_rotr(e, 14), p_rotr(e, 18)), p_rotr(e, 41));
            ch = p_xor(p_and(e, f), p_and(p_not(e), g));
            t1 = p_add(p_add(p_add(p_add(h, S1), ch), SHA512_K[j]), W[j]);
            S0 = p_xor(p_xor(p_rotr(a, 28), p_rotr(a, 34)), p_rotr(a, 39));
            maj = p_xor(p_xor(p_and(a, b), p_and(a, c)), p_and(b, c));
            t2 = p_add(S0, maj);
            h = g; g = f; f = e; e = p_add(d, t1); d = c; c = b; b = a; a = p_add(t1, t2);
        }
        H[0] = p_add(H[0], a); H[1] = p_add(H[1], b); H[2] = p_add(H[2], c); H[3] = p_add(H[3], d);
        H[4] = p_add(H[4], e); H[5] = p_add(H[5], f); H[6] = p_add(H[6], g); H[7] = p_add(H[7], h);
    }
    var out = [];
    for (i = 0; i < 8; i++) {
        out.push((H[i][0] >>> 24) & 255, (H[i][0] >>> 16) & 255, (H[i][0] >>> 8) & 255, H[i][0] & 255,
            (H[i][1] >>> 24) & 255, (H[i][1] >>> 16) & 255, (H[i][1] >>> 8) & 255, H[i][1] & 255);
    }
    return out;
}

/* ---------------------------------------------------------------- AES-128 CBC encrypt */
var AES_SBOX = unhex('637c777bf26b6fc53001672bfed7ab76ca82c97dfa5947f0add4a2af9ca472c0b7fd9326363ff7cc34a5e5f171d8311504c723c31896059a071280e2eb27b27509832c1a1b6e5aa0523bd6b329e32f8453d100ed20fcb15b6acbbe394a4c58cfd0efaafb434d338545f9027f503c9fa851a3408f929d38f5bcb6da2110fff3d2cd0c13ec5f974417c4a77e3d645d197360814fdc222a908846eeb814de5e0bdbe0323a0a4906245cc2d3ac629195e479e7c8376d8dd54ea96c56f4ea657aae08ba78252e1ca6b4c6e8dd741f4bbd8b8a703eb5664803f60e613557b986c11d9ee1f8981169d98e949b1e87e9ce5528df8ca1890dbfe6426841992d0fb054bb16');
function aesExpand(key) {
    var w = [], i, temp, rcon = 1;
    for (i = 0; i < 4; i++) w[i] = [(key[i * 4] << 24) | (key[i * 4 + 1] << 16) | (key[i * 4 + 2] << 8) | key[i * 4 + 3]];
    for (i = 4; i < 44; i++) {
        temp = w[i - 1][0] >>> 0;
        if (i % 4 === 0) {
            temp = ((temp << 8) | (temp >>> 24)) >>> 0;
            temp = ((AES_SBOX[(temp >>> 24) & 255] << 24) | (AES_SBOX[(temp >>> 16) & 255] << 16) | (AES_SBOX[(temp >>> 8) & 255] << 8) | AES_SBOX[temp & 255]) >>> 0;
            temp = (temp ^ (rcon << 24)) >>> 0;
            rcon = (rcon << 1) ^ ((rcon & 0x80) ? 0x11b : 0);
        }
        w[i] = [(w[i - 4][0] ^ temp) >>> 0];
    }
    return w;
}
function aesBlock(block, w) {
    var s = [], i, r, t, a, b, c, d;
    for (i = 0; i < 16; i++) s[i] = block[i] ^ ((w[i >> 2][0] >>> (24 - (i & 3) * 8)) & 255);
    for (r = 1; r <= 10; r++) {
        for (i = 0; i < 16; i++) s[i] = AES_SBOX[s[i]];
        // ShiftRows
        t = [s[0], s[5], s[10], s[15], s[4], s[9], s[14], s[3], s[8], s[13], s[2], s[7], s[12], s[1], s[6], s[11]];
        s = t;
        if (r !== 10) {
            for (i = 0; i < 4; i++) {
                a = s[i * 4]; b = s[i * 4 + 1]; c = s[i * 4 + 2]; d = s[i * 4 + 3];
                var x = a ^ b ^ c ^ d;
                s[i * 4] = a ^ x ^ xtime(a ^ b);
                s[i * 4 + 1] = b ^ x ^ xtime(b ^ c);
                s[i * 4 + 2] = c ^ x ^ xtime(c ^ d);
                s[i * 4 + 3] = d ^ x ^ xtime(d ^ a);
            }
        }
        for (i = 0; i < 16; i++) s[i] = (s[i] ^ ((w[r * 4 + (i >> 2)][0] >>> (24 - (i & 3) * 8)) & 255)) & 255;
    }
    return s;
}
function xtime(v) { var x = (v << 1) & 0xff; return (v & 0x80) ? (x ^ 0x1b) : x; }
var AES_ISBOX = [];
(function () { var i; for (i = 0; i < 256; i++) AES_ISBOX[AES_SBOX[i]] = i; }());
function aesGmul(a, b) {
    var p = 0, i;
    for (i = 0; i < 8; i++) {
        if (b & 1) p ^= a;
        a = (a & 0x80) ? (((a << 1) & 255) ^ 0x1b) : ((a << 1) & 255);
        b >>= 1;
    }
    return p & 255;
}
function aesBlockDecrypt(block, w) {
    var s = [], i, r, t, a, b, c, d;
    for (i = 0; i < 16; i++) s[i] = block[i] ^ ((w[40 + (i >> 2)][0] >>> (24 - (i & 3) * 8)) & 255);
    for (r = 9; r >= 1; r--) {
        // InvShiftRows (inverse of the encrypt ShiftRows layout).
        t = [s[0], s[13], s[10], s[7], s[4], s[1], s[14], s[11], s[8], s[5], s[2], s[15], s[12], s[9], s[6], s[3]];
        s = t;
        for (i = 0; i < 16; i++) s[i] = AES_ISBOX[s[i]];
        for (i = 0; i < 16; i++) s[i] = (s[i] ^ ((w[r * 4 + (i >> 2)][0] >>> (24 - (i & 3) * 8)) & 255)) & 255;
        // InvMixColumns
        for (i = 0; i < 4; i++) {
            a = s[i * 4]; b = s[i * 4 + 1]; c = s[i * 4 + 2]; d = s[i * 4 + 3];
            s[i * 4] = aesGmul(a, 14) ^ aesGmul(b, 11) ^ aesGmul(c, 13) ^ aesGmul(d, 9);
            s[i * 4 + 1] = aesGmul(a, 9) ^ aesGmul(b, 14) ^ aesGmul(c, 11) ^ aesGmul(d, 13);
            s[i * 4 + 2] = aesGmul(a, 13) ^ aesGmul(b, 9) ^ aesGmul(c, 14) ^ aesGmul(d, 11);
            s[i * 4 + 3] = aesGmul(a, 11) ^ aesGmul(b, 13) ^ aesGmul(c, 9) ^ aesGmul(d, 14);
        }
    }
    t = [s[0], s[13], s[10], s[7], s[4], s[1], s[14], s[11], s[8], s[5], s[2], s[15], s[12], s[9], s[6], s[3]];
    s = t;
    for (i = 0; i < 16; i++) s[i] = AES_ISBOX[s[i]];
    for (i = 0; i < 16; i++) s[i] = (s[i] ^ ((w[i >> 2][0] >>> (24 - (i & 3) * 8)) & 255)) & 255;
    return s;
}
function aesCbcDecryptRaw(data, key, iv) {
    var w = aesExpand(key), out = [], prev = iv.slice(), i, j, block, dec;
    for (i = 0; i + 16 <= data.length; i += 16) {
        block = [];
        for (j = 0; j < 16; j++) block[j] = data[i + j];
        dec = aesBlockDecrypt(block, w);
        for (j = 0; j < 16; j++) { out.push((dec[j] ^ prev[j]) & 255); prev[j] = block[j]; }
    }
    return out;
}
function aesCbcEncrypt(data, key, iv) {
    var w = aesExpand(key), out = [], prev = iv.slice(), i, block, enc;
    var padded = data.slice(), n = 16 - (data.length % 16);
    for (i = 0; i < n; i++) padded.push(n);
    for (i = 0; i < padded.length; i += 16) {
        block = [];
        for (var j = 0; j < 16; j++) block[j] = (padded[i + j] ^ prev[j]) & 255;
        enc = aesBlock(block, w);
        for (j = 0; j < 16; j++) { out.push(enc[j]); prev[j] = enc[j]; }
    }
    return out;
}

/* ---------------------------------------------------------------- gzip (stored) */
var CRC_TABLE = (function () { var t = [], c, n, k; for (n = 0; n < 256; n++) { c = n; for (k = 0; k < 8; k++) c = (c & 1) ? (0xedb88320 ^ (c >>> 1)) : (c >>> 1); t[n] = c >>> 0; } return t; }());
function crc32(bytes) { var c = 0xffffffff, i; for (i = 0; i < bytes.length; i++) c = (CRC_TABLE[(c ^ bytes[i]) & 255] ^ (c >>> 8)) >>> 0; return (c ^ 0xffffffff) >>> 0; }
function gzipStored(data) {
    var out = [0x1f, 0x8b, 8, 0, 0, 0, 0, 0, 0, 0xff], i = 0, n, len, crc = crc32(data), sz = data.length >>> 0;
    while (i < data.length || (data.length === 0 && i === 0)) {
        n = Math.min(65535, data.length - i);
        out.push(i + n >= data.length ? 1 : 0);
        out.push(n & 255, (n >>> 8) & 255, (~n) & 255, ((~n) >>> 8) & 255);
        for (var j = 0; j < n; j++) out.push(data[i + j]);
        i += n;
        if (data.length === 0) break;
    }
    out.push(crc & 255, (crc >>> 8) & 255, (crc >>> 16) & 255, (crc >>> 24) & 255);
    out.push(sz & 255, (sz >>> 8) & 255, (sz >>> 16) & 255, (sz >>> 24) & 255);
    return out;
}

/* ---------------------------------------------------------------- SM3 */
function rol32(x, n) { n &= 31; if (n === 0) return x >>> 0; return ((x << n) | (x >>> (32 - n))) >>> 0; }
function sm3(data) {
    var msg = data.slice(), bitLen = data.length * 8, i, j;
    msg.push(0x80);
    while (msg.length % 64 !== 56) msg.push(0);
    for (i = 0; i < 8; i++) msg.push(i < 4 ? 0 : Math.floor(bitLen / Math.pow(2, 8 * (7 - i))) & 255);
    var v = [0x7380166f, 0x4914b2b9, 0x172442d7, 0xda8a0600, 0xa96f30bc, 0x163138aa, 0xe38dee4d, 0xb0fb0e4e];
    function p0(x) { return (x ^ rol32(x, 9) ^ rol32(x, 17)) >>> 0; }
    function p1(x) { return (x ^ rol32(x, 15) ^ rol32(x, 23)) >>> 0; }
    for (i = 0; i < msg.length; i += 64) {
        var w = [], w1 = [], a, b, c, d, e, f, g, h;
        for (j = 0; j < 16; j++) w[j] = ((msg[i + j * 4] << 24) | (msg[i + j * 4 + 1] << 16) | (msg[i + j * 4 + 2] << 8) | msg[i + j * 4 + 3]) >>> 0;
        for (j = 16; j < 68; j++) w[j] = (p1((w[j - 16] ^ w[j - 9] ^ rol32(w[j - 3], 15)) >>> 0) ^ rol32(w[j - 13], 7) ^ w[j - 6]) >>> 0;
        for (j = 0; j < 64; j++) w1[j] = (w[j] ^ w[j + 4]) >>> 0;
        a = v[0]; b = v[1]; c = v[2]; d = v[3]; e = v[4]; f = v[5]; g = v[6]; h = v[7];
        for (j = 0; j < 64; j++) {
            var t = j < 16 ? 0x79cc4519 : 0x7a879d8a;
            var ss1 = rol32((rol32(a, 12) + e + rol32(t, j)) >>> 0, 7);
            var ss2 = (ss1 ^ rol32(a, 12)) >>> 0;
            var ff = j < 16 ? (a ^ b ^ c) : ((a & b) | (a & c) | (b & c));
            var gg = j < 16 ? (e ^ f ^ g) : ((e & f) | ((~e) & g));
            var tt1 = (ff + d + ss2 + w1[j]) >>> 0;
            var tt2 = (gg + h + ss1 + w[j]) >>> 0;
            d = c; c = rol32(b, 9); b = a; a = tt1;
            h = g; g = rol32(f, 19); f = e; e = p0(tt2);
        }
        v[0] = (v[0] ^ a) >>> 0; v[1] = (v[1] ^ b) >>> 0; v[2] = (v[2] ^ c) >>> 0; v[3] = (v[3] ^ d) >>> 0;
        v[4] = (v[4] ^ e) >>> 0; v[5] = (v[5] ^ f) >>> 0; v[6] = (v[6] ^ g) >>> 0; v[7] = (v[7] ^ h) >>> 0;
    }
    var out = [];
    for (i = 0; i < 8; i++) out.push((v[i] >>> 24) & 255, (v[i] >>> 16) & 255, (v[i] >>> 8) & 255, v[i] & 255);
    return out;
}

/* ---------------------------------------------------------------- Helios */
function le32(v) { v >>>= 0; return [v & 255, (v >>> 8) & 255, (v >>> 16) & 255, (v >>> 24) & 255]; }
function rol64(a, n) {
    n %= 64;
    if (n === 0) return [a[0], a[1]];
    if (n === 32) return [a[1], a[0]];
    if (n < 32) return [((a[0] << n) | (a[1] >>> (32 - n))) >>> 0, ((a[1] << n) | (a[0] >>> (32 - n))) >>> 0];
    n -= 32;
    return [((a[1] << n) | (a[0] >>> (32 - n))) >>> 0, ((a[0] << n) | (a[1] >>> (32 - n))) >>> 0];
}
function helios(ts, random, profile) {
    var seed = le32(random), sum = md5(seed.concat(utf8('8662'))), hx = [], i;
    for (i = 0; i < sum.length; i++) { hx.push('0123456789abcdef'.charAt(sum[i] >> 4)); hx.push('0123456789abcdef'.charAt(sum[i] & 15)); }
    var hxb = utf8(hx.join(''));
    var words = [];
    for (i = 0; i < 4; i++) words[i] = [(hxb[i * 8 + 7] << 24 | hxb[i * 8 + 6] << 16 | hxb[i * 8 + 5] << 8 | hxb[i * 8 + 4]) >>> 0, (hxb[i * 8 + 3] << 24 | hxb[i * 8 + 2] << 16 | hxb[i * 8 + 1] << 8 | hxb[i * 8]) >>> 0];
    var ring = words.slice(), prev = words[0], state = [prev];
    for (i = 1; i <= 34; i++) {
        var src = ring[i], r = p_xor(p_add(rol64(src, 56), prev), [0, (i - 1) >>> 0]);
        prev = p_xor(rol64(prev, 3), r);
        state.push(prev); ring.push(r);
    }
    var plain = '' + ts + '-' + profile + '-8662';
    var pb = utf8(plain), pad = 16 - (pb.length % 16);
    for (i = 0; i < pad; i++) pb.push(pad);
    var out = le32(random);
    for (var off = 0; off < pb.length; off += 16) {
        var x = [(pb[off + 7] << 24 | pb[off + 6] << 16 | pb[off + 5] << 8 | pb[off + 4]) >>> 0, (pb[off + 3] << 24 | pb[off + 2] << 16 | pb[off + 1] << 8 | pb[off]) >>> 0];
        var y = [(pb[off + 15] << 24 | pb[off + 14] << 16 | pb[off + 13] << 8 | pb[off + 12]) >>> 0, (pb[off + 11] << 24 | pb[off + 10] << 16 | pb[off + 9] << 8 | pb[off + 8]) >>> 0];
        for (i = 0; i < 34; i++) {
            y = p_xor(p_add(rol64(y, 56), x), state[i]);
            x = p_xor(rol64(x, 3), y);
        }
        var blk = [x[1] & 255, (x[1] >>> 8) & 255, (x[1] >>> 16) & 255, (x[1] >>> 24) & 255, x[0] & 255, (x[0] >>> 8) & 255, (x[0] >>> 16) & 255, (x[0] >>> 24) & 255,
            y[1] & 255, (y[1] >>> 8) & 255, (y[1] >>> 16) & 255, (y[1] >>> 24) & 255, y[0] & 255, (y[0] >>> 8) & 255, (y[0] >>> 16) & 255, (y[0] >>> 24) & 255];
        out = out.concat(blk);
    }
    return b64(out);
}


/* ---------------------------------------------------------------- Medusa v1 */
var MT = [];
(function () {
    var i;
    for (i = 0; i < 4; i++) {
        MT[i] = {
            sbox: unhex(M_SBOX[i]), perm: unhex(M_PERM[i]),
            t2: unhex(M_T2[i]), key: unhex(M_KEY[i])
        };
    }
}());
var M_TEMPLATE_B = unhex(M_TEMPLATE), M_PREFIX_B = unhex(M_PREFIX);
var M_KEY32_B = unhex(M_KEY32), M_KEY20_B = unhex(M_KEY20), M_AESIV_B = unhex(M_AESIV);
var M_PROG_B = unhex(M_PROG);
var F13_BRANCH_CONST = [0x84, 0x96, 0x77, 0x9d, 0xd4, 0x15, 0x0b, 0xf8];
function ror32(x, n) { n &= 31; if (n === 0) return x >>> 0; return ((x >>> n) | (x << (32 - n))) >>> 0; }
function rol8(x, n) { n &= 7; if (n === 0) return x & 255; return (((x << n) | (x >>> (8 - n))) & 255); }
function pbVarint(v) {
    var out = [];
    v = Math.floor(v);
    while (v >= 128) { out.push(0x80 | (v % 128)); v = Math.floor(v / 128); }
    out.push(v & 127);
    return out;
}
function pbParse(buf) {
    var out = [], i = 0, key, shift, b, f, wt, v, sh, ln;
    while (i < buf.length) {
        key = 0; shift = 1;
        do { b = buf[i++]; key += (b & 127) * shift; shift *= 128; } while (b & 128);
        f = Math.floor(key / 8); wt = key & 7;
        if (wt === 0) {
            v = 0; sh = 1;
            do { b = buf[i++]; v += (b & 127) * sh; sh *= 128; } while (b & 128);
            out.push({ n: f, w: 0, u: v, b: null });
        } else if (wt === 2) {
            ln = 0; sh = 1;
            do { b = buf[i++]; ln += (b & 127) * sh; sh *= 128; } while (b & 128);
            out.push({ n: f, w: 2, u: 0, b: buf.slice(i, i + ln) }); i += ln;
        } else if (wt === 5) { out.push({ n: f, w: 5, u: 0, b: buf.slice(i, i + 4) }); i += 4; }
        else if (wt === 1) { out.push({ n: f, w: 1, u: 0, b: buf.slice(i, i + 8) }); i += 8; }
        else break;
    }
    return out;
}
function pbBuild(fields) {
    var out = [], i, f;
    for (i = 0; i < fields.length; i++) {
        f = fields[i];
        if (f.w === 0) { out = out.concat(pbVarint(f.n * 8)); out = out.concat(pbVarint(f.u)); }
        else if (f.w === 2) { out = out.concat(pbVarint(f.n * 8 + 2)); out = out.concat(pbVarint(f.b.length)); out = out.concat(f.b); }
        else { out = out.concat(pbVarint(f.n * 8 + f.w)); out = out.concat(f.b); }
    }
    return out;
}
function pbApply(f, patch) {
    if (!Object.prototype.hasOwnProperty.call(patch, f.n)) return f;
    var v = patch[f.n];
    if (typeof v === 'number') { f.u = v; f.b = null; f.w = 0; }
    else { f.b = v; f.u = 0; f.w = 2; }
    return f;
}
function pbPatch(src, patch) {
    var fs = pbParse(src), i;
    for (i = 0; i < fs.length; i++) fs[i] = pbApply(fs[i], patch);
    return pbBuild(fs);
}
function pbPatchNested2(src, outer, mid, patch) {
    var fs = pbParse(src), i, j, sub;
    for (i = 0; i < fs.length; i++) {
        if (fs[i].n === outer && fs[i].w === 2) {
            sub = pbParse(fs[i].b);
            for (j = 0; j < sub.length; j++) {
                if (sub[j].n === mid && sub[j].w === 2) sub[j].b = pbPatch(sub[j].b, patch);
            }
            fs[i].b = pbBuild(sub);
        }
    }
    return pbBuild(fs);
}
function pbFieldBytes(src, num) {
    var fs = pbParse(src), i;
    for (i = 0; i < fs.length; i++) if (fs[i].n === num) return fs[i].b;
    return null;
}
function keyHash(key, r) {
    return sm3(key.concat(le32(r)).concat(key));
}
function keyHashExtra(r) {
    var b2 = (r >>> 16) & 255, b3 = (r >>> 24) & 255;
    var e = (((r >>> 5) & 0x7f800) | b3) ^ (b2 >>> 5);
    return (~(b2 ^ e)) >>> 0;
}
function xmxor(data, key) {
    var n = data.length, out = new Array(n), i, idx, k1, k2, t, v;
    for (i = 0; i < n; i++) {
        idx = (i * 4) & 28; k1 = key[idx]; k2 = key[idx + 1];
        t = (~((rol8(data[i], 4) + k1) & 0xffffffff)) >>> 0;
        t = (t ^ k2) >>> 0;
        t = rol8(t & 255, 3);
        v = (((k2 + t) & 0xffffffff) ^ k1) >>> 0;
        out[n - 1 - i] = (~v) & 255;
    }
    if (n < 3) return out;
    var esi = out[n - 2] ^ out[n - 1], r8 = out[0], r9 = esi;
    esi = (~esi) & 255;
    var rsi = (esi + r8) & 0xffffffff;
    out[0] = rsi & 255;
    var r10 = ((out[n - 1] ^ (rsi & 255)) & 0xffffffff) ^ 0xfffffffe;
    var esi2 = r10 & 255;
    rsi = (esi2 + out[1]) & 0xffffffff;
    out[1] = rsi & 255;
    var r10c = out[2];
    r9 = (r9 - r8) & 0xffffffff;
    var sil = rol8(rsi & 255, 3);
    var r8v = (((r9 & 255) ^ sil) ^ 2) >>> 0;
    out[2] = (r8v + r10c) & 255;
    for (i = 0; i < n - 4; i++) {
        var r8d = rol8(out[i + 2], 3);
        var r9d = ((out[i + 1] ^ r8d) ^ (i + 3)) >>> 0;
        r9d = (~r9d) >>> 0;
        out[i + 3] = ((r9d & 255) + out[i + 3]) & 255;
    }
    out[n - 1] = out[n - 2] ^ out[n - 1];
    var total = 0;
    for (i = 1; i < n; i++) total = (total + out[i]) >>> 0;
    out[0] = ((((out[0] ^ (out[1] & 255)) >>> 0) + total) & 255);
    return out;
}
function xtime2(v) { var x = (v << 1) & 0xff; return (v & 0x80) ? (x ^ 0x1b) : x; }
function mixColumns(s) {
    var out = s.slice(), j, a, b, c, d, x, y, z;
    for (j = 0; j < 4; j++) {
        a = s[j]; b = s[j + 4]; c = s[j + 8]; d = s[j + 12];
        x = b ^ a; y = c ^ x; z = d ^ y;
        out[j] = xtime2(x) ^ z ^ a;
        out[j + 4] = b ^ xtime2(b ^ c) ^ z;
        out[j + 8] = c ^ xtime2(c ^ d) ^ z;
        out[j + 12] = d ^ xtime2(a ^ d) ^ z;
    }
    return out;
}
function blockCipher(t) { return { sbox: t.sbox, perm: t.perm, t2: t.t2, k: t.key }; }
function bAddKey(c, s, rcx) {
    var out = s.slice(), i;
    for (i = 0; i < 16; i++) out[i] = s[i] ^ c.k[(i >> 2) * 4 + rcx * 16 + c.perm[i & 3]];
    return out;
}
function bEncryptBlock(c, input) {
    var s = bAddKey(c, input, 0), rcx, i, j, w, words, perm2, blk;
    for (rcx = 1; rcx <= 2; rcx++) {
        for (i = 0; i < 16; i++) s[i] = c.sbox[s[i]];
        words = [s.slice(0, 4), s.slice(4, 8), s.slice(8, 12), s.slice(12, 16)];
        for (i = 0; i < 4; i++) for (j = 0; j < 4; j++) s[i * 4 + j] = words[c.perm[i]][j];
        perm2 = [];
        for (i = 0; i < 16; i++) perm2[i] = s[c.t2[i]];
        s = perm2;
        if (rcx === 1) {
            for (w = 0; w < 4; w++) {
                blk = s.slice(w * 4, w * 4 + 4);
                for (j = 0; j < 4; j++) s[w * 4 + j] = blk[c.perm[j]];
            }
            s = mixColumns(s);
        }
        s = bAddKey(c, s, rcx);
    }
    for (i = 0; i < 16; i++) s[i] = s[i] ^ c.k[16 + i];
    return s;
}
function keyBits(data) {
    var k = [], i, d;
    for (i = 0; i < 31; i++) {
        d = data.slice(i * 8, i * 8 + 8);
        k[i] = (((d[0] >> 4) & 2) | (d[1] & 0x40) | ((d[2] >> 2) & 1) | ((d[3] << 3) & 0x80) | ((d[4] >> 1) & 4) | ((d[5] << 3) & 0x10) | ((d[6] << 5) & 0x20) | ((d[7] >> 4) & 8)) & 255;
    }
    k[31] = 1;
    return k;
}
function cipherEncrypt(c, data, iv) {
    var k = keyBits(data), in0 = [], in1 = [], i, out, b0, b1, ks, b;
    for (i = 0; i < 16; i++) in0[i] = iv[i] ^ k[i];
    b0 = bEncryptBlock(c, in0);
    for (i = 0; i < 16; i++) in1[i] = b0[i] ^ k[16 + i];
    b1 = bEncryptBlock(c, in1);
    ks = b0.concat(b1);
    out = data.slice();
    for (i = 0; i < 31; i++) {
        b = ks[i];
        out[i * 8] = (out[i * 8] & 0xdf) | ((b << 4) & 0x20);
        out[i * 8 + 1] = (out[i * 8 + 1] & 0xbf) | (b & 0x40);
        out[i * 8 + 2] = (out[i * 8 + 2] & 0xfb) | ((b << 2) & 4);
        out[i * 8 + 3] = (out[i * 8 + 3] & 0xef) | ((b >> 3) & 0x10);
        out[i * 8 + 4] = (out[i * 8 + 4] & 0xf7) | ((b << 1) & 8);
        out[i * 8 + 5] = (out[i * 8 + 5] & 0xfd) | ((b >> 3) & 2);
        out[i * 8 + 6] = (out[i * 8 + 6] & 0xfe) | ((b >> 5) & 1);
        out[i * 8 + 7] = (out[i * 8 + 7] & 0x7f) | ((b << 4) & 0x80);
    }
    return [ks[31]].concat(out);
}
function f13Mix(d, c, i) {
    if ((i & 1) === 0) return ((((d << 6) ^ (d >>> 4) ^ d) >>> 0) ^ c) >>> 0;
    return (~(((d >>> 7) ^ d ^ ((d << 12) | c)) >>> 0)) >>> 0;
}
function sumMD5(data) {
    var d = 0x20220420, n = Math.min(data.length, 12), i, b, orig;
    for (i = 0; i < n; i++) {
        b = data[i];
        if ((i & 1) === 0) { orig = d; d = (d ^ (d >>> 3)) >>> 0; d = (d ^ (orig << 7) ^ b) >>> 0; }
        else { orig = d; d = (d ^ (d >>> 5)) >>> 0; d = (d ^ (~((orig << 11) | b))) >>> 0; }
    }
    return (((d | 4) & 0xffffffff) ^ 0x1000000) >>> 0;
}
function f13Ch(x, y, z) { return ((x & y) | ((~x) & z)) >>> 0; }
function f13Px(x, y, z) { return (((~x) | y) ^ z) >>> 0; }
function f13Branch2(d, s1, s2, s3, n) {
    var m = d & 13, v = (m * 0x56) & 0xffffffff;
    var idx = Math.floor(((v >>> 15) & 255) + ((v >>> 8) & 255));
    var seed = (((n >>> 0) + M_T2VALS[idx]) & 0xffffffff) >>> 0;
    var sh = (seed + 5) & 7, fb = [], i, j, raw;
    for (i = 0; i < 8; i++) { raw = F13_BRANCH_CONST[i]; fb[i] = (((raw * 0x101) >>> sh) & 255); }
    var buf = s1.concat(s2, s3, fb, [0xa0, 0x01, 0x00, 0x00]);
    var w = [], k = [], init = [], st, prog;
    for (i = 0; i < 16; i++) w[i] = ((buf[i * 4]) | (buf[i * 4 + 1] << 8) | (buf[i * 4 + 2] << 16) | (buf[i * 4 + 3] << 24)) >>> 0;
    for (i = 0; i < M_DATK2.length; i++) k[i] = ror32(M_DATK2[i], (seed + 1) & 31);
    for (i = 0; i < 8; i++) init[i] = ror32(M_CONST2[i], (i >= 4 ? seed + 6 : seed) & 31);
    prog = M_PROG_B.slice(idx * 64, idx * 64 + 64);
    st = [init[1], init[2], init[3], init[0]];
    for (i = 0; i < 64; i++) {
        var blk = i >> 4, lane = i & 3, tgt = 3 - lane, add = (tgt + 1) & 3, f;
        if (blk === 0) f = [f13Ch(st[0], st[1], st[2]), f13Ch(st[3], st[0], st[1]), f13Ch(st[2], st[3], st[0]), f13Ch(st[1], st[2], st[3])][lane];
        else if (blk === 1) f = [f13Ch(st[2], st[0], st[1]), f13Ch(st[1], st[3], st[0]), f13Ch(st[0], st[2], st[3]), f13Ch(st[3], st[1], st[2])][lane];
        else if (blk === 2) f = [st[0] ^ st[1] ^ st[2], st[0] ^ st[1] ^ st[3], st[0] ^ st[2] ^ st[3], st[1] ^ st[2] ^ st[3]][lane] >>> 0;
        else f = [f13Px(st[2], st[0], st[1]), f13Px(st[1], st[3], st[0]), f13Px(st[0], st[2], st[3]), f13Px(st[3], st[1], st[2])][lane];
        var mid = (k[i] + w[prog[i]] + st[tgt] + f) >>> 0;
        st[tgt] = (st[add] + rol32(mid, M_ROT2[blk][i & 15])) >>> 0;
    }
    var core = [];
    for (i = 0; i < 4; i++) { var vv = (((init[i] + st[(i + 3) & 3]) & 0xffffffff) ^ init[i + 4]) >>> 0; core = core.concat(le32(vv)); }
    return core.concat(le32(sumMD5(core)));
}
function hashF13(s1, s2, s3, n) {
    var h = 0x20230928, i, j, out, mix, raw, groups = [s1, s2, s3];
    for (i = 0; i < 3; i++) for (j = 0; j < groups[i].length; j++) h = f13Mix(h, groups[i][j], j);
    var sel = Math.floor((h & 15) / 3), rem = (h & 15) - 3 * sel;
    if (rem === 1) { out = s1.slice(0, 16).concat(s2); mix = s1.concat(s2); return out.concat(le32(sumMD5(mix))); }
    if (rem === 2) return f13Branch2(h, s1, s2, s3, n);
    var sv = M_SELC[sel], lo = sv & 255, nlow = n & 255;
    var k = [], init = [], st, sp, fb = [], sh;
    for (i = 0; i < M_DATK.length; i++) k[i] = ror32(M_DATK[i], (lo + nlow + 1) & 31);
    for (i = 0; i < 8; i++) init[i] = ror32(M_CONST8[i], (lo + nlow) & 31);
    sh = (lo + nlow + 2) & 7;
    for (i = 0; i < 4; i++) { raw = (0xd76145fa >>> (8 * i)) & 255; fb[i] = ((raw * 0x101) >>> sh) & 255; }
    var buf = s1.concat(s2, s3, fb, [0, 0, 0, 0, 0, 0, 1, 0xa0]);
    var W = [];
    for (i = 0; i + 4 <= buf.length; i += 4) W.push(((buf[i] << 24) | (buf[i + 1] << 16) | (buf[i + 2] << 8) | buf[i + 3]) >>> 0);
    for (i = 0; i < 112; i++) {
        var a = W[i + 1], b = W[i + 14];
        var f = ((a >>> 3) ^ rol32(a, 25) ^ rol32(a, 14)) >>> 0;
        var g = ((b >>> 10) ^ rol32(b, 15) ^ rol32(b, 13)) >>> 0;
        W.push((W[i] + W[i + 9] + f + g) >>> 0);
    }
    sp = M_SELPARAMS[sel];
    st = init.slice();
    for (var blk = 0; blk < sp.c; blk++) {
        var a0 = st[sp.i[0]], a1 = st[sp.i[1]], a2 = st[sp.i[2]], a3 = st[sp.i[3]], a4 = st[sp.i[4]], a5 = st[sp.i[5]], a6 = st[sp.i[6]];
        var t = W[(blk + sv) & 0x7f];
        t = (t + ((a0 & (a2 ^ a3)) ^ a2)) >>> 0;
        t = (t + (rol32(a0, 7) ^ rol32(a0, 21) ^ rol32(a0, 26))) >>> 0;
        t = (t + k[(blk + sv) & 0x3f] + a4) >>> 0;
        var nb = (((((a1 | a5) & a6) | (a1 & a5)) + (rol32(a1, 10) ^ rol32(a1, 19) ^ rol32(a1, 30))) >>> 0);
        var old7 = st[7], oldI8 = st[sp.i[8]];
        for (j = 7; j >= 1; j--) st[j] = st[j - 1];
        st[0] = old7;
        st[sp.i[9]] = (nb + t) >>> 0;
        st[sp.i[7]] = (oldI8 + t) >>> 0;
    }
    var rawb = [];
    for (i = 0; i < 8; i++) { var q = (st[i] + init[i]) >>> 0; rawb.push((q >>> 24) & 255, (q >>> 16) & 255, (q >>> 8) & 255, q & 255); }
    var core = [];
    for (i = 0; i < 16; i++) core[i] = rawb[i] ^ rawb[16 + i];
    return core.concat(le32(sumMD5(core)));
}
function medusa(pathQuery, ts, deviceID, body, r0, r1, r2) {
    var qi = pathQuery.indexOf('?'), q = qi >= 0 ? pathQuery.substring(qi + 1) : pathQuery;
    var qh = sm3(utf8(q)), bodySum = new Array(16), i;
    for (i = 0; i < 16; i++) bodySum[i] = 0;
    if (body && body.length) bodySum = md5(body);
    var f13 = hashF13(qh, bodySum, le32(ts >>> 0), ts);
    var patch = {};
    patch[3] = (r0 << 1) >>> 0;
    patch[12] = ((ts << 1) >>> 0);
    patch[17] = ((ts << 1) >>> 0);
    patch[14] = qh.slice(0, 6);
    patch[13] = f13;
    var src = pbPatch(M_TEMPLATE_B, patch);
    src = pbPatchNested2(src, 23, 13, { 1: ((ts << 1) >>> 0) });
    if (deviceID) {
        src = pbPatch(src, { 5: utf8(deviceID) });
        src = pbPatchNested2(src, 23, 12, { 4: utf8(deviceID) });
    }
    var kh = keyHash(M_KEY32_B, r1);
    var payload = M_PREFIX_B.concat(xmxor(src, kh));
    var rev = payload.slice().reverse();
    var extra = le32(keyHashExtra(r1));
    var body2 = [];
    for (i = 0; i < rev.length; i++) body2[i] = rev[i] ^ extra[(~i) & 3];
    var f13b = 0, ff = pbFieldBytes(src, 13);
    if (ff && ff.length) f13b = ff[0];
    var flags = (((qh[0] & 0x3f) << 14) | ((f13b & 0x3f) << 8)) >>> 0;
    var pkt = [0x35].concat(le32(r2), le32((flags | 0x18000001) >>> 0), body2);
    pkt.push((r1 >>> 16) & 255, (r1 >>> 24) & 255);
    var c = blockCipher(MT[ts & 3]);
    var enc = cipherEncrypt(c, pkt, M_AESIV_B);
    var ks = le32(ts >>> 0), hdr = [];
    for (i = 0; i < 20; i++) hdr[i] = M_KEY20_B[i] ^ ks[i % 4];
    var blob = hdr.concat([r1 & 255, (r1 >>> 8) & 255, 0, 1], enc);
    return b64(blob);
}
/* ---------------------------------------------------------------- SHA-256 (medusa device derivation) */
var SHA256_K = [
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
];
function sha256(data) {
    var msg = data.slice(), bitLen = data.length * 8, i, j;
    msg.push(0x80);
    while (msg.length % 64 !== 56) msg.push(0);
    msg.push(0, 0, 0, 0, (bitLen >>> 24) & 255, (bitLen >>> 16) & 255, (bitLen >>> 8) & 255, bitLen & 255);
    var h0 = 0x6a09e667, h1 = 0xbb67ae85, h2 = 0x3c6ef372, h3 = 0xa54ff53a;
    var h4 = 0x510e527f, h5 = 0x9b05688c, h6 = 0x1f83d9ab, h7 = 0x5be0cd19;
    for (i = 0; i < msg.length; i += 64) {
        var w = [], a = h0, b = h1, c = h2, d = h3, e = h4, f = h5, g = h6, h = h7;
        for (j = 0; j < 16; j++) w[j] = ((msg[i + j * 4] << 24) | (msg[i + j * 4 + 1] << 16) | (msg[i + j * 4 + 2] << 8) | msg[i + j * 4 + 3]) >>> 0;
        for (j = 16; j < 64; j++) {
            var x = w[j - 15], y = w[j - 2];
            var s0 = ((x >>> 7) | (x << 25)) ^ ((x >>> 18) | (x << 14)) ^ (x >>> 3);
            var s1 = ((y >>> 17) | (y << 15)) ^ ((y >>> 19) | (y << 13)) ^ (y >>> 10);
            w[j] = (w[j - 16] + s0 + w[j - 7] + s1) >>> 0;
        }
        for (j = 0; j < 64; j++) {
            var S1 = ((e >>> 6) | (e << 26)) ^ ((e >>> 11) | (e << 21)) ^ ((e >>> 25) | (e << 7));
            var ch = (e & f) ^ ((~e) & g);
            var t1 = (h + S1 + ch + SHA256_K[j] + w[j]) >>> 0;
            var S0 = ((a >>> 2) | (a << 30)) ^ ((a >>> 13) | (a << 19)) ^ ((a >>> 22) | (a << 10));
            var maj = (a & b) ^ (a & c) ^ (b & c);
            var t2 = (S0 + maj) >>> 0;
            h = g; g = f; f = e; e = (d + t1) >>> 0; d = c; c = b; b = a; a = (t1 + t2) >>> 0;
        }
        h0 = (h0 + a) >>> 0; h1 = (h1 + b) >>> 0; h2 = (h2 + c) >>> 0; h3 = (h3 + d) >>> 0;
        h4 = (h4 + e) >>> 0; h5 = (h5 + f) >>> 0; h6 = (h6 + g) >>> 0; h7 = (h7 + h) >>> 0;
    }
    var out = [], hs = [h0, h1, h2, h3, h4, h5, h6, h7];
    for (i = 0; i < 8; i++) out.push((hs[i] >>> 24) & 255, (hs[i] >>> 16) & 255, (hs[i] >>> 8) & 255, hs[i] & 255);
    return out;
}
function f32round(x) {
    if (typeof Math.fround === 'function') return Math.fround(x);
    var b = v5F32Bits(x), sign = (b >>> 31) & 1, e = (b >>> 23) & 255, f = b & 0x7fffff, m, out;
    if (e === 0) out = f / 8388608 * Math.pow(2, -126);
    else if (e === 255) out = f ? NaN : Infinity;
    else out = (1 + f / 8388608) * Math.pow(2, e - 127);
    return sign ? -out : out;
}

/* ---------------------------------------------------------------- Medusa V5 / Argus 551 / Ladon */
var V5_LICENSE = '646637794';
var V5_MAGIC = unhex('2d4b4fca49750d433fb5ae2c226dcc56');
var V5_SIGN_KEY = unhex('b23c2a470a20d105dc3f8c4438f8272ed46d6c89ffdcdedd5108698d26e9489d');
var V5_SDK_VERSION = 'v04.10.03-ml-android';
var V5_SDK_CODE = 0x040a0300;
var V5_ENV_VERSION = 'v04.10.03.04-bugfix';
var V5_INIT = [0xbbb5de72, 0xd4638d5b, 0x92a5f73b, 0x89f8a1c9];
var V5_CON2 = [[2, 0, 3, 1], [1, 3, 2, 0], [3, 2, 1, 0], [2, 3, 1, 0]];
var V5_ORDER = [
    [0, 9, 14, 15, 4, 13, 2, 7, 8, 1, 6, 3, 12, 5, 10, 11],
    [0, 9, 14, 11, 4, 13, 2, 3, 8, 1, 6, 15, 12, 5, 10, 7],
    [0, 9, 14, 3, 4, 13, 2, 15, 8, 1, 6, 11, 12, 5, 10, 7],
    [0, 9, 14, 15, 4, 13, 2, 3, 8, 1, 6, 11, 12, 5, 10, 7]
];
var V5_WIRE = [6, 5, 3, 4, 2, 7, 1, 0];
var V5_COMPACT = [1, 7, 3, 6, 2, 0, 4, 5];
var V5_SBOX_HEX = '53290fe9e51f316f90f74a7e034d367784ab49237cd0135cdc632c322fd3be0e2624a417ecd9151a7ff64f60730a87f9445ec6ada2f865d22b696c4188f24c0df37b75510b939f6bc2fe6883e68bc8c722181ba0bdb08c9871b50c9a16b46eea8eed20ba4b8a14e0fcf1468dbbef05a93e5a9d7dcf06898635c1fd99f5de287a80c594daaab19b6279fbd75070cb52eb2555c456e39e7839853874e2f0013ac0b64742d8ca10e4b79c955de8b843ce4ed464a6a72ed508091c92e7b3eedd1e1dd12afac321618fa3d65f9167c982f43d66a53c6a1997585b346dbf9672ff37cdbc073b2dae11453304df00815476b2a13fccdb30b957a8acafe127400248591238922563e36406d37a24100b7902a028044e218453c2a399199c9d13dc40c55ba67e502273850ebdc1a2e2188b8f2d9e3cb909b8c46a2a9f4a6dd93007eafa65b7b3a881aa908cc74f0ad76bbbb58617c37012ca05a469fd44e62eecf1e4272ce860c0ae5eadf99b20d8f0234174006f3f110d7657d01645d4eff8f71471cbfe1cb2f52648727bf3c9de55153e031b4d61757db63dbf7782eeafe9018a8891362fb14759ac32bab03b349aeb5a377c5156be4c8dfbe13a684bda39cf836697c894545fe0f2491acea9fc6252f4ff1e0fe72bd2df6e67a7f635e5bcc6d1a5dd951d89960887a18eb40c785cdb1f80ed42299333ab98cdd67f316cd54346585dccd759fb722789b08807cc0fda293f7e5e1819bb0353517020b31d3d00374952bea2c421e862040a9ec892a05b266b7a0d0cc316f483b81af39715657ffe32ad8de0c13077646035236ee5363e5f900e9a7cf850a81cd9960b6df73317226f99eaa6fff15cec34acb98246639b918ab2851466a7cdfc4ad1b52c2ae95a58d3734e47ddd5b7560193f644ef9c408b7dee39b4d6aabf4de761e3252d4c7ba3843187745d55e6a5db05d42b45caed43c0c5d0b64bfa9d94a4a9d8f2f0e1a108dcfd288fd2bc1fc7bd675412138169cb09249875ba3b68cfb11180afae104fc9789571c6dfce02413886796ae21e3c488cc21b9f423a066c2eabf98e2fdeeb5776e4f5d09a515ba58cbbab3e37b09fd4f6d9244df80512e84cd7956be301cf64f1429d58577cc241f3a2c655144f81aaf95a4e108da894b38970561ae9002619fbbac91fa922ed202bfc62cb08e0de2a7f3631435f8b47c8a3c563b4db4071ce74c46da6fa696a9e282d1e825d663b93bfd56c48dce1884bb10fccea063929f746443fd830a4232e53da21a1f2d1bdfebc3a02c10a1b8ad31d04fd616590d272ac737e98eb33af60528716bee78ec0ee8699031177277d9cff32542c67caf5f44591681335ae0e178f3409a7803db83892dde5b9b7f0c750e24aef077badd678a09b850b84ec1597e4963cb5e675df1c0d6fb618496ecd76c35c798325590c2fb27a5e';
var V5_SBOX_CACHE = null;
function v5Sbox() {
    if (!V5_SBOX_CACHE) V5_SBOX_CACHE = unhex(V5_SBOX_HEX);
    return V5_SBOX_CACHE;
}
var V5_K = [
    0xa7aefe20, 0x7149f1d6, 0x47e4ca07, 0xe9b58f67, 0x93b924de, 0xc614d0f5, 0x38afe0ef, 0xb2bbad73,
    0xe24444c3, 0x9d3aec9b, 0xdf7b37e4, 0xd8b16d40, 0xf8ac31b8, 0x76b9a90b, 0x31d833ee, 0x953fce64,
    0x6a6b2b48, 0x8c138276, 0x6d24a010, 0x18da124b, 0xbbeb82ee, 0x39f7ea56, 0x149f4fe1, 0x229946bc,
    0x0327f309, 0xf4f50e66, 0x62d569aa, 0x78419f92, 0x4db088a7, 0x7430a018, 0xf31d88f4, 0x2f4ed651,
    0x9b13fe59, 0x45c5910d, 0x374bf0ec, 0xd5a5b69e, 0xefaceb16, 0x714f4811, 0x4c98233b, 0xc9e6e7b1,
    0xd0623b3f, 0xdf5e4f6f, 0xccb31244, 0xaddab856, 0x6faf9c9e, 0x62804e10, 0x6fa7e29d, 0x7e429d51,
    0xcdb31e01, 0xb339e419, 0xe497a8a3, 0xebeca6bc, 0x1746cd57, 0xfbf4f54a, 0xd5ea2a8b, 0xb4f02ed2,
    0x0512b192, 0xefad4d29, 0xd59bec05, 0x2a1436e2, 0xfaea73c1, 0x1ebdbae8, 0x8ff257bd, 0x2d59351d
];
var V5_F13_ORDER = [
    0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15,
    0, 10, 5, 14, 3, 4, 15, 13, 6, 1, 12, 8, 9, 7, 11, 2,
    8, 10, 3, 1, 14, 3, 7, 2, 5, 0, 13, 9, 11, 4, 15, 12,
    8, 9, 15, 10, 2, 6, 5, 13, 13, 1, 7, 3, 11, 14, 4, 12
];
var V5_SHIFT = [];
(function () {
    var i, j;
    for (i = 0; i < 4; i++) for (j = 0; j < 16; j++) V5_SHIFT.push(M_ROT2[i][j]);
}());
var V5_IV = [0x79e0f2fb, 0xc8b52570, 0xebc2f8cd, 0x7c104d93];
var V5_FINAL = [0x19be4866, 0xe85986b4, 0xe19b326e, 0x71d1d7d4];

var ARGUS_LICENSE_ID = '1611921764';
var ARGUS_SIGN_KEY = unhex('fc78e0a9657a0c748ce51559903ccf03510e51d3cff232d71343e88a321c5304');
var ARGUS_AES_KEY = unhex('d31e3718288a1027baab59f146a09a9c');
var ARGUS_AES_IV = unhex('ea180a0336ed352fcd24e4d50018ae54');
var ARGUS_MASK = [0xf2, 0xf7, 0xfc, 0xff, 0xf2, 0xf7, 0xfc, 0xff];
var ARGUS_TAIL = [0xea, 0xfb, 0x2c, 0xfe, 0x85, 0x68, 0x51, 0x91, 0x54];

function u64leBytes(b, o) {
    return [
        (b[o + 4] | (b[o + 5] << 8) | (b[o + 6] << 16) | (b[o + 7] << 24)) >>> 0,
        (b[o] | (b[o + 1] << 8) | (b[o + 2] << 16) | (b[o + 3] << 24)) >>> 0
    ];
}
function u64writeLE(b, o, v) {
    b[o] = v[1] & 255; b[o + 1] = (v[1] >>> 8) & 255; b[o + 2] = (v[1] >>> 16) & 255; b[o + 3] = (v[1] >>> 24) & 255;
    b[o + 4] = v[0] & 255; b[o + 5] = (v[0] >>> 8) & 255; b[o + 6] = (v[0] >>> 16) & 255; b[o + 7] = (v[0] >>> 24) & 255;
}
function v5Bit64(v, pos) {
    if (pos < 32) return (v[1] >>> pos) & 1;
    return (v[0] >>> (pos - 32)) & 1;
}
function v5SimonKeys() {
    var k = [], i, x, bit, pos, z = [0x3dc94c3a, 0x046d678b];
    for (i = 0; i < 4; i++) k[i] = u64leBytes(ARGUS_SIGN_KEY, i * 8);
    for (i = 4; i < 72; i++) {
        x = p_xor(rol64(k[i - 1], 61), k[i - 3]);
        x = p_xor(x, rol64(x, 63));
        pos = (i - 4) % 62;
        bit = v5Bit64(z, pos);
        k[i] = p_xor(p_not(k[i - 4]), x);
        k[i] = p_xor(k[i], [0, (bit ^ 3) >>> 0]);
    }
    return k;
}
function v5SimonEncrypt(data) {
    var keys = v5SimonKeys(), out = data.slice(), at, a, b, i, t, next;
    for (at = 0; at + 16 <= out.length; at += 16) {
        a = u64leBytes(out, at);
        b = u64leBytes(out, at + 8);
        for (i = 0; i < 72; i++) {
            t = p_xor(p_and(rol64(b, 1), rol64(b, 8)), rol64(b, 2));
            t = p_xor(t, keys[i]);
            next = p_xor(a, t);
            a = b;
            b = next;
        }
        u64writeLE(out, at, a);
        u64writeLE(out, at + 8, b);
    }
    return out;
}
function v5Varint(v) {
    var out = [];
    v = Math.floor(v);
    while (v >= 128) { out.push(0x80 | (v % 128)); v = Math.floor(v / 128); }
    out.push(v & 127);
    return out;
}
function v5KeyBytes(tag, wire) { return v5Varint((tag << 3) | wire); }
function v5Bytes(tag, body) {
    var out = v5KeyBytes(tag, 2);
    out = out.concat(v5Varint(body.length), body);
    return out;
}
function v5Str(tag, s) { return v5Bytes(tag, utf8(s)); }
function v5Int(tag, v) { return v5KeyBytes(tag, 0).concat(v5Varint(v)); }
function v5SInt(tag, v) { return v5Int(tag, v >= 0 ? v * 2 : -v * 2 - 1); }
function v5Empty(tag) { return v5KeyBytes(tag, 2).concat([0]); }
function v5F32Bits(x) {
    if (x === 0) return 0;
    var sign = x < 0 ? 0x80000000 : 0, e, m, frac, exp, bits;
    x = Math.abs(x);
    e = Math.floor(Math.log(x) / Math.LN2);
    m = x / Math.pow(2, e);
    if (m < 1) { e--; m *= 2; }
    if (m >= 2) { e++; m /= 2; }
    frac = Math.round((m - 1) * 8388608);
    if (frac >= 8388608) { frac = 0; e++; }
    if (e < -126) {
        frac = Math.round(x / Math.pow(2, -149));
        return (sign | frac) >>> 0;
    }
    exp = e + 127;
    if (exp >= 255) return (sign | 0x7f800000) >>> 0;
    bits = (sign | (exp << 23) | frac) >>> 0;
    return bits;
}
function v5Float(tag, v) {
    var b = v5F32Bits(v);
    return v5KeyBytes(tag, 5).concat([b & 255, (b >>> 8) & 255, (b >>> 16) & 255, (b >>> 24) & 255]);
}
function v5Ror8(v, n) { n &= 7; if (n === 0) return v & 255; return ((v >> n) | (v << (8 - n))) & 255; }
function v5F13Variant(qh, bodyMD5, ts) {
    var v = 0x20230928, groups = [qh, bodyMD5, le32(ts)], i, j, d, c, inner;
    for (i = 0; i < 3; i++) {
        for (j = 0; j < groups[i].length; j++) {
            d = v; c = groups[i][j];
            if ((j & 1) === 0) v = ((((d << 6) ^ (d >>> 4) ^ d) >>> 0) ^ c) >>> 0;
            else v = (~(((d >>> 7) ^ d ^ ((d << 12) | c)) >>> 0)) >>> 0;
        }
    }
    return v & 15;
}
function v5F13Tail(head) {
    var h = 0x20220420, i, out;
    for (i = 0; i < 8; i++) {
        if ((i & 1) === 0) h = ((h << 7) ^ head[i] ^ (h >>> 3) ^ h) >>> 0;
        else h = (~((((h << 11) | head[i]) ^ (h >>> 5) ^ h) >>> 0)) >>> 0;
    }
    out = le32(h);
    out[0] &= 0xdb;
    out[3] ^= 1;
    return out;
}
function v5F13HeadMD5(qh, bodyMD5, ts) {
    var in52 = qh.concat(bodyMD5, le32(ts)), pad = [], m = [], iv = [], a, b, c, d, i, f, k, x, state = [], out = [];
    var w = function (at) { return (in52[at] | (in52[at + 1] << 8) | (in52[at + 2] << 16) | (in52[at + 3] << 24)) >>> 0; };
    for (i = 0; i < 8; i++) pad[i] = v5Ror8(F13_BRANCH_CONST[i], (ts - 1) & 7);
    m = [
        w(36), w(32), (pad[0] | (pad[1] << 8) | (pad[2] << 16) | (pad[3] << 24)) >>> 0, w(24),
        w(40), w(28), (pad[4] | (pad[5] << 8) | (pad[6] << 16) | (pad[7] << 24)) >>> 0, w(44),
        w(0), w(4), w(8), 0x1a0,
        w(48), w(16), w(20), w(12)
    ];
    for (i = 0; i < 4; i++) iv[i] = ror32(V5_IV[i], (ts + 2) & 31);
    a = iv[0]; b = iv[1]; c = iv[2]; d = iv[3];
    for (i = 0; i < 64; i++) {
        if (i < 16) f = (d ^ (b & (c ^ d))) >>> 0;
        else if (i < 32) f = (c ^ (d & (b ^ c))) >>> 0;
        else if (i < 48) f = (b ^ c ^ d) >>> 0;
        else f = (c ^ (b | (~d))) >>> 0;
        k = ror32(V5_K[i], (ts + 3 + Math.floor(i / 16)) & 31);
        x = (a + f + m[V5_F13_ORDER[i]] + k) >>> 0;
        var na = d, nb = (b + rol32(x, V5_SHIFT[i])) >>> 0, nc = b, nd = c;
        a = na; b = nb; c = nc; d = nd;
    }
    state = [a, b, c, d];
    for (i = 0; i < 4; i++) {
        var val = (((iv[i] + state[i]) >>> 0) ^ ror32(V5_FINAL[i], (ts + 8) & 31)) >>> 0;
        out = out.concat(le32(val));
    }
    return out;
}
function v5ExpandWords(data) {
    var di = [], i, off, di0, di1, di14, r1, r2;
    for (off = 0; off + 4 <= data.length; off += 4) {
        di.push(((data[off] << 24) | (data[off + 1] << 16) | (data[off + 2] << 8) | data[off + 3]) >>> 0);
    }
    di0 = di[0];
    for (i = 0; i < 112; i++) {
        di1 = di[i + 1];
        di14 = di[i + 14];
        r1 = (rol32(di1, 14) ^ rol32(di1, 25) ^ (di1 >>> 3)) >>> 0;
        r2 = (rol32(di14, 13) ^ rol32(di14, 15) ^ (di14 >>> 10)) >>> 0;
        di.push((di0 + di[i + 9] + r1 + r2) >>> 0);
        di0 = di1;
    }
    return di;
}
function v5MixRounds(state, rounds, di, tt, ivV1) {
    var i, base, w, n1, n2, n4, n5, n6, n7, oldv, last, ns, j;
    for (i = 0; i < rounds[0]; i++) {
        base = (ivV1 + i) >>> 0;
        w = di[base & 127];
        n1 = (((state[rounds[3]] ^ state[rounds[4]]) & state[rounds[1]]) ^ state[rounds[3]]) >>> 0;
        n2 = (rol32(state[rounds[1]], 26) ^ rol32(state[rounds[1]], 21) ^ rol32(state[rounds[1]], 7)) >>> 0;
        n4 = (w + n1 + n2 + tt[base & 63] + state[rounds[5]]) >>> 0;
        n5 = (rol32(state[rounds[2]], 30) ^ rol32(state[rounds[2]], 19) ^ rol32(state[rounds[2]], 10)) >>> 0;
        n6 = ((state[rounds[2]] & state[rounds[6]]) | ((state[rounds[2]] | state[rounds[6]]) & state[rounds[7]])) >>> 0;
        n7 = (n5 + n6) >>> 0;
        oldv = state[rounds[9]];
        last = state[state.length - 1];
        ns = [last];
        for (j = 0; j < state.length - 1; j++) ns.push(state[j]);
        ns[rounds[10]] = (n7 + n4) >>> 0;
        ns[rounds[8]] = (oldv + n4) >>> 0;
        state = ns;
    }
    return state;
}
function v5F13HeadSHA(qh, bodyMD5, ts) {
    var seed = 0x9d4a97c2, count = (seed + ts) >>> 0, table = [], pad = [0xfa, 0x45, 0x61, 0xd7], i;
    var words, initial = [], state, result = [], out = [];
    for (i = 0; i < M_DATK.length; i++) table[i] = ror32(M_DATK[i], (count + 1) & 31);
    for (i = 0; i < 4; i++) pad[i] = ((pad[i] | (pad[i] << 8)) >> ((count + 2) & 7)) & 255;
    words = v5ExpandWords(qh.concat(bodyMD5, le32(ts), pad, [0, 0, 0, 0, 0, 0, 1, 0xa0]));
    for (i = 0; i < 8; i++) initial[i] = ror32(M_CONST8[i], count & 31);
    state = v5MixRounds(initial.slice(), [96, 1, 3, 4, 0, 6, 5, 2, 0, 7, 7], words, table, seed);
    for (i = 0; i < 8; i++) {
        var v = (state[i] + initial[i]) >>> 0;
        result.push((v >>> 24) & 255, (v >>> 16) & 255, (v >>> 8) & 255, v & 255);
    }
    for (i = 0; i < 16; i++) out[i] = result[i] ^ result[i + 16];
    return out;
}
function v5F13(qh, bodyMD5, ts) {
    var variant = v5F13Variant(qh, bodyMD5, ts), head;
    if (variant === 5) head = v5F13HeadMD5(qh, bodyMD5, ts);
    else if (variant === 12) head = v5F13HeadSHA(qh, bodyMD5, ts);
    else return null;
    return head.concat(v5F13Tail(head));
}
function v5AddCon(state, keys, offset, con2) {
    var i, j;
    for (i = 0; i < 4; i++) for (j = 0; j < 4; j++) state[i][j] = (state[i][j] ^ keys[offset + i][con2[j]]) & 255;
}
function v5Sub(state, box, con2) {
    var i, j, old = [];
    for (i = 0; i < 4; i++) for (j = 0; j < 4; j++) state[i][j] = box[state[i][j]];
    for (i = 0; i < 4; i++) old[i] = state[i].slice();
    for (i = 0; i < 4; i++) state[i] = old[con2[i]];
}
function v5Shift(state, order) {
    var flat = [], i;
    for (i = 0; i < 4; i++) flat = flat.concat(state[i]);
    for (i = 0; i < 16; i++) state[Math.floor(i / 4)][i % 4] = flat[order[i]];
}
function v5ShiftCon(state, con2) {
    var old = [], i;
    for (i = 0; i < 4; i++) old[i] = state[i].slice();
    for (i = 0; i < 4; i++) state[i] = old[i].slice();
    for (i = 0; i < 4; i++) {
        var row = [];
        for (var j = 0; j < 4; j++) row[j] = state[i][con2[j]];
        state[i] = row;
    }
}
function v5Mix(state) {
    var i, t, u, xt = function (x) { var v = (x << 1); if (x & 128) v ^= 0x1b; return v & 255; };
    for (i = 0; i < 4; i++) {
        t = state[0][i] ^ state[1][i] ^ state[2][i] ^ state[3][i];
        u = state[0][i];
        state[0][i] = (state[0][i] ^ t ^ xt(state[0][i] ^ state[1][i])) & 255;
        state[1][i] = (state[1][i] ^ t ^ xt(state[1][i] ^ state[2][i])) & 255;
        state[2][i] = (state[2][i] ^ t ^ xt(state[2][i] ^ state[3][i])) & 255;
        state[3][i] = (state[3][i] ^ t ^ xt(state[3][i] ^ u)) & 255;
    }
}
function v5ExpandKey(key, init, box) {
    var initial = [], expanded = [], keys = [], i, le = le32(init), at, a, b, c, d, t, rounds = 8;
    for (i = 0; i < 4; i++) initial = initial.concat(le);
    for (i = 0; i < 16; i++) expanded[i] = (initial[i] ^ key[i]) & 255;
    for (i = 0; i < 32; i++) expanded.push(0);
    for (i = 4; i < 12; i++) {
        at = 4 * (i - 1);
        a = expanded[at]; b = expanded[at + 1]; c = expanded[at + 2]; d = expanded[at + 3];
        if ((i & 3) === 0) {
            t = (((init >>> (rounds & 24)) ^ box[b]) & 255);
            b = box[c]; c = box[d]; d = box[a]; a = t;
        }
        rounds += 2;
        expanded[at + 4] = (a ^ expanded[at - 12]) & 255;
        expanded[at + 5] = (b ^ expanded[at - 11]) & 255;
        expanded[at + 6] = (c ^ expanded[at - 10]) & 255;
        expanded[at + 7] = (d ^ expanded[at - 9]) & 255;
    }
    for (i = 0; i < 12; i++) keys.push(expanded.slice(i * 4, i * 4 + 4));
    return keys;
}
function v5Block(value, keys, box, con2, order) {
    var state = [value.slice(0, 4), value.slice(4, 8), value.slice(8, 12), value.slice(12, 16)], r, i, j, out = [];
    v5AddCon(state, keys, 0, con2);
    for (r = 1; r < 3; r++) {
        v5Sub(state, box, con2);
        v5Shift(state, order);
        if (r === 1) {
            v5ShiftCon(state, con2);
            v5Mix(state);
        }
        v5AddCon(state, keys, r * 4, con2);
    }
    for (i = 0; i < 4; i++) for (j = 0; j < 4; j++) state[i][j] = (state[i][j] ^ keys[4 + i][j]) & 255;
    for (i = 0; i < 4; i++) out = out.concat(state[i]);
    return out;
}
function v5Encrypt(data, key, iv, ts) {
    var word = ts & 3, box = v5Sbox().slice(word * 256, word * 256 + 256), keys = v5ExpandKey(key, V5_INIT[word], box);
    var con2 = V5_CON2[word], order = V5_ORDER[word], plain = [], i, j, at, first, second, bits, out = data.slice();
    for (i = 0; i < 32; i++) plain[i] = 0;
    for (i = 0; i < 31; i++) {
        for (j = 0; j < 8; j++) {
            at = i * 8 + j;
            if (at < data.length) plain[i] |= ((data[at] >> V5_WIRE[j]) & 1) << V5_COMPACT[j];
        }
    }
    plain[31] = 1;
    first = v5Block(xor16(plain.slice(0, 16), iv), keys, box, con2, order);
    second = v5Block(xor16(plain.slice(16, 32), first), keys, box, con2, order);
    bits = first.concat(second);
    for (i = 0; i < 31; i++) {
        for (j = 0; j < 8; j++) {
            at = i * 8 + j;
            if (at < out.length) out[at] = (out[at] & ~(1 << V5_WIRE[j])) | (((bits[i] >> V5_COMPACT[j]) & 1) << V5_WIRE[j]);
        }
    }
    return [bits[31]].concat(out);
}
function xor16(a, b) {
    var out = [], i;
    for (i = 0; i < 16; i++) out[i] = (a[i] ^ b[i]) & 255;
    return out;
}
function v5Seal(message, input, rnd, flags) {
    var hash = keyHash(V5_SIGN_KEY, rnd.Key), seed = le32(keyHashExtra(rnd.Key));
    var transformed = flags.concat(xmxor(message, hash)), i, packed, check, enc, prefix, blob;
    transformed.reverse();
    for (i = 0; i < transformed.length; i++) transformed[i] = (transformed[i] ^ seed[(~i) & 3]) & 255;
    check = ((0x18000001 | ((input.querySM3[0] & 63) << 14) | ((input.digest[0] & 63) << 8)) >>> 0);
    packed = [0xca].concat(le32(rnd.Packed), le32(check), transformed,
        [(rnd.Key >>> 16) & 255, (rnd.Key >>> 24) & 255]);
    enc = v5Encrypt(packed, md5(V5_SIGN_KEY.slice(0, 16)), md5(V5_SIGN_KEY.slice(16, 32)), input.ts);
    prefix = le32(5).concat(V5_MAGIC);
    for (i = 0; i < prefix.length; i++) prefix[i] = (prefix[i] ^ ((input.ts >>> ((i & 3) * 8)) & 255)) & 255;
    blob = prefix.concat([rnd.Key & 255, (rnd.Key >>> 8) & 255, 0, 1], enc);
    return b64(blob);
}
var V5_PROC_ENV = null;
var V5_COUNT = 20 + ((new Date()).getTime() % 100);
function v5NextCount() { V5_COUNT++; return V5_COUNT; }
function v5DefaultEnv(now) {
    return {
        PID: 4321, PPID: 1234, LaunchMillis: now,
        Clock18: 766353820, Clock19: 16, Clock20: -1072050540,
        Channel: 'xiaomi_8662_64',
        UnH: 2398682137, Fkd: 1963693275, Pd: 1442983616, Sts: 27,
        Lp: '2|520830913092|521433182354|2078052786776|1081701896',
        Fl: '0|0|2523408538|2586339478|997724116|0|0|0|0|606600138',
        Status: 369, Device: null
    };
}
function v5ProcessEnv() {
    if (!V5_PROC_ENV) {
        var now = (new Date()).getTime();
        V5_PROC_ENV = v5DefaultEnv(now);
        V5_PROC_ENV.PID = 3000 + (now % 25000);
        V5_PROC_ENV.PPID = 500 + (Math.floor(now / 25000) % 700);
    }
    return V5_PROC_ENV;
}
function v5DeviceOf(query, deviceID) {
    var model = qvalue(query, 'device_type'), hash, pick, storage, memory, day = 86400000;
    if (!model) return null;
    hash = sha256(utf8('medusa-device\x00' + deviceID));
    pick = function (i, n) {
        var v = (hash[i * 4] | (hash[i * 4 + 1] << 8) | (hash[i * 4 + 2] << 16) | (hash[i * 4 + 3] << 24)) >>> 0;
        return v % n;
    };
    storage = f32round(f32round([106.83, 108.57, 229.36, 233.91, 487.62][pick(0, 5)]) + f32round(pick(1, 400) / 1000));
    memory = f32round(f32round([5.37, 7.42, 11.18, 15.07][pick(2, 4)]) + f32round(pick(3, 90) / 1000));
    return {
        AppVersion: qvalue(query, 'version_name'), Model: model,
        Brand: qvalue(query, 'device_brand'), OSVersion: qvalue(query, 'os_version'),
        InstallMillis: 1795440816000 - day - pick(4, 20 * day),
        StorageGB: storage,
        StorageFreeGB: f32round(storage * f32round(0.25 + f32round(pick(5, 500) / 1000))),
        MemoryGB: memory,
        MemoryFreeGB: f32round(0.35 + f32round(pick(6, 900) / 1000))
    };
}
function v5EnvFor(query, deviceID) {
    var src = v5ProcessEnv(), env = {}, k;
    for (k in src) if (Object.prototype.hasOwnProperty.call(src, k)) env[k] = src[k];
    env.Device = v5DeviceOf(query, deviceID);
    env.Status = env.Device ? 369 : 377;
    return env;
}
function v5EmuDevice(deviceID, env) {
    var out = [], tag, notSet = '!notset!';
    out = out.concat(v5SInt(1, 1), v5Str(3, '8662'), v5Str(4, deviceID));
    for (tag = 5; tag <= 40; tag++) {
        if (tag === 5 || tag === 6 || (tag >= 11 && tag <= 13) || tag === 15 || tag === 22 || (tag >= 30 && tag <= 37)) out = out.concat(v5Str(tag, notSet));
        else if ((tag >= 7 && tag <= 10) || tag === 14 || (tag >= 23 && tag <= 25) || tag === 27 || tag === 29 || tag === 38) out = out.concat(v5SInt(tag, -999999));
        else if (tag >= 16 && tag <= 21) out = out.concat(v5Float(tag, -999999));
        else if (tag === 26 || tag === 28 || tag === 40) out = out.concat(v5SInt(tag, env.LaunchMillis));
    }
    return out;
}
function v5RealDevice(deviceID, env, nowMillis) {
    var d = env.Device, out = [], notSet = '!notset!', noPerm = '!noperm!';
    out = out.concat(
        v5SInt(1, 1), v5Str(3, '8662'), v5Str(4, deviceID),
        v5Str(5, notSet), v5Str(6, noPerm), v5SInt(7, -888888), v5SInt(8, -888888),
        v5SInt(9, 2), v5SInt(10, -888888), v5Str(11, notSet), v5Str(12, 'Asia/Shanghai,8'),
        v5Str(13, 'zh_CN'), v5SInt(14, 8),
        v5Float(16, d.StorageGB), v5Float(17, d.StorageFreeGB),
        v5Float(18, d.MemoryGB), v5Float(19, d.MemoryFreeGB),
        v5Float(20, f32round(d.StorageGB * 2)), v5Float(21, f32round(d.StorageFreeGB * 2)),
        v5Str(22, d.OSVersion || notSet), v5SInt(23, 60), v5SInt(24, 10),
        v5SInt(25, d.InstallMillis), v5SInt(26, env.LaunchMillis + 540),
        v5SInt(27, d.InstallMillis), v5SInt(28, nowMillis),
        v5SInt(29, 1), v5Str(30, d.Model || notSet), v5Str(31, d.Brand || notSet),
        v5Str(32, notSet), v5Str(33, notSet), v5Str(34, notSet),
        v5Str(35, d.Brand || notSet), v5Str(36, notSet),
        v5SInt(38, 3), v5SInt(40, env.LaunchMillis)
    );
    return out;
}
function v5EnvBytes(ts, deviceID, env, rnd) {
    var nowMillis = ts * 1000 + (rnd.Message % 1000), out;
    if (env.Device) {
        var uptime = ts - Math.floor(env.LaunchMillis / 1000);
        if (uptime < 1) uptime = 1;
        out = [];
        out = out.concat(v5SInt(1, uptime), v5Str(6, V5_ENV_VERSION), v5SInt(7, env.PID),
            v5Str(8, env.Channel), v5Bytes(12, v5RealDevice(deviceID, env, nowMillis)),
            v5Empty(13), v5Str(14, env.Device.AppVersion || '!notset!'), v5SInt(15, env.PPID),
            v5SInt(18, ts + env.Clock18), v5SInt(19, ts + env.Clock19), v5SInt(20, ts + env.Clock20));
        return out;
    }
    return v5Str(6, V5_ENV_VERSION).concat(v5SInt(7, env.PID), v5Str(8, env.Channel),
        v5Bytes(12, v5EmuDevice(deviceID, env)), v5Empty(13), v5Str(14, '!notset!'),
        v5SInt(15, env.PPID), v5SInt(18, ts + env.Clock18),
        v5SInt(19, ts + env.Clock19), v5SInt(20, ts + env.Clock20));
}
function v5EnvJSON(env) {
    return '{"cmr":16777216,"cmr2":16777216,"un_h":' + env.UnH + ',"vpn":0,"sts":' + env.Sts +
        ',"kd":0,"fkd":' + env.Fkd + ',"pd":' + env.Pd + ',"lp":' + JSON.stringify(env.Lp) +
        ',"fl":' + JSON.stringify(env.Fl) + ',"dyn":"","do":0,"tk":true}';
}
function v5Counters(env) {
    if (!env.Device) return v5SInt(1, 694367).concat(v5SInt(2, 694367), v5SInt(3, 694367), v5SInt(5, 694367));
    return v5SInt(1, v5NextCount()).concat(v5SInt(2, 5), v5SInt(3, 694367), v5SInt(5, 694367));
}
function v5BuildMessage(input, deviceID, env, rnd, flags) {
    var out = v5Bytes(1, V5_MAGIC);
    out = out.concat(v5SInt(2, 5), v5SInt(3, rnd.Message), v5Str(4, '8662'), v5Str(5, deviceID), v5Str(6, V5_LICENSE));
    if (env.Device && env.Device.AppVersion) out = out.concat(v5Str(7, env.Device.AppVersion));
    out = out.concat(v5Str(8, V5_SDK_VERSION), v5SInt(9, V5_SDK_CODE), v5Bytes(10, flags),
        v5SInt(12, input.ts), v5Bytes(13, input.digest), v5Bytes(14, input.querySM3.slice(0, 6)),
        v5Bytes(15, v5Counters(env)), v5SInt(17, input.ts), v5Str(20, 'none'), v5SInt(21, env.Status),
        v5Bytes(23, v5EnvBytes(input.ts, deviceID, env, rnd)), v5Str(24, v5EnvJSON(env)));
    return out;
}
function v5SealPlayback(query, bodyBytes, ts, nowMillis, deviceID, fixedEnv, fixedRnd) {
    var bodyMD5 = zeros16(), rnd, env, flags = [0, 0, 0, 0, 0, 0, 0, 0], input, digest;
    if (bodyBytes && bodyBytes.length) bodyMD5 = md5(bodyBytes);
    digest = v5F13(sm3(utf8(query)), bodyMD5, ts);
    if (!digest) return null;
    env = fixedEnv || v5EnvFor(query, deviceID);
    rnd = fixedRnd || { Message: rnd31(), Key: rnd31(), Packed: rnd31() };
    input = { querySM3: sm3(utf8(query)), bodyMD5: bodyMD5, digest: digest, ts: ts };
    return v5Seal(v5BuildMessage(input, deviceID, env, rnd, flags), input, rnd, flags);
}
/* 75132 (7.5.1.32) 是当前 App 版本：混合播放路由
   /novel/player/multi_video_model/:dr_scene/v1/ + BODY 只有
   biz_param/dr_scene/mixed_video_id_map，query 里不再带
   pv_player / player_so_load / host_abi / dragon_device_type /
   compliance_status / need_personal_recommend（APK diff 74932→75132）。 */
var HG_PLAY_VERSION = '75132';
var HG_PLAY_VERSION_NAME = '7.5.1.32';
function v5PlayerPairs(d, rt) {
    return {
        device_platform: 'android', os: 'android', ssmix: 'a', _rticket: String(rt),
        cdid: d.CDID, channel: d.Channel, aid: '8662', app_name: 'novelread',
        version_code: HG_PLAY_VERSION, version_name: HG_PLAY_VERSION_NAME,
        manifest_version_code: HG_PLAY_VERSION, update_version_code: HG_PLAY_VERSION,
        resolution: d.Resolution, dpi: d.DPI, device_type: d.DeviceType, device_brand: d.DeviceBrand,
        language: 'zh', os_api: d.OSAPI, os_version: d.OSVersion, ac: 'wifi',
        iid: d.InstallID, device_id: d.DeviceID
    };
}
// legacy 路由 /novel/player/video_model/v1/ 仍按 7.3.9.32 的完整参数集发送，
// 它和精简后的 player query 不能共用一份 pairs。
function v5LegacyPairs(d, rt) {
    return {
        device_platform: 'android', os: 'android', ssmix: 'a', _rticket: String(rt),
        cdid: d.CDID, channel: d.Channel, aid: '8662', app_name: 'novelread',
        version_code: '73932', version_name: '7.3.9.32',
        manifest_version_code: '73932', update_version_code: '73932',
        resolution: d.Resolution, dpi: d.DPI, device_type: d.DeviceType, device_brand: d.DeviceBrand,
        language: 'zh', os_api: d.OSAPI, os_version: d.OSVersion, ac: 'wifi',
        host_abi: 'arm64-v8a', dragon_device_type: 'phone', pv_player: '73932',
        compliance_status: '0', need_personal_recommend: '1', player_so_load: '1',
        is_android_pad_screen: '0', iid: d.InstallID, device_id: d.DeviceID,
        openudid: d.OpenUDID
    };
}
function v5SignPlayer(pairs, bodyBytes, nowMillis, d) {
    var ts = Math.floor(nowMillis / 1000), bodyMD5 = bodyBytes && bodyBytes.length ? md5(bodyBytes) : zeros16();
    var qh, query, off, rt, medusa;
    for (off = 0; off < 1024; off++) {
        rt = nowMillis + off;
        pairs._rticket = String(rt);
        query = qencode(pairs);
        qh = sm3(utf8(query));
        if (v5F13(qh, bodyMD5, ts)) break;
    }
    if (off >= 1024) return null;
    medusa = v5SealPlayback(query, bodyBytes, ts, nowMillis, d.DeviceID, null, null);
    if (!medusa) return null;
    return {
        query: query, ts: ts, ticket: String(rt), khronos: String(ts),
        medusa: medusa, helios: helios(ts, rnd32(), V5_LICENSE)
    };
}
function v5SignLegacy(pairs, bodyBytes, nowMillis, d) {
    var bodyMD5 = md5(bodyBytes), qh, query, off, rt, ts, medusa;
    for (off = 0; off < 256; off++) {
        rt = nowMillis + off;
        ts = Math.floor(rt / 1000);
        pairs.ts = String(ts);
        pairs._rticket = String(rt);
        query = qencode(pairs);
        qh = sm3(utf8(query));
        if (v5F13(qh, bodyMD5, ts)) break;
    }
    if (off >= 256) return null;
    medusa = v5SealPlayback(query, bodyBytes, ts, nowMillis, d.DeviceID, null, null);
    if (!medusa) return null;
    return {
        query: query, ts: ts, ticket: String(rt), khronos: String(ts),
        medusa: medusa, helios: helios(ts, rnd32(), V5_LICENSE),
        argus: argusHeader(query, bodyMD5, ts, rnd32(), '8662', d.DeviceID, d.InstallID),
        ladon: ladonHeader(ts, rnd32(), '8662')
    };
}
function v5Pkcs7(data) {
    var out = data.slice(), n = 16 - (data.length % 16), i;
    for (i = 0; i < n; i++) out.push(n);
    return out;
}
function aesCbcRaw(data, key, iv) {
    var w = aesExpand(key), out = [], prev = iv.slice(), i, j, block, enc;
    for (i = 0; i < data.length; i += 16) {
        block = [];
        for (j = 0; j < 16; j++) block[j] = (data[i + j] ^ prev[j]) & 255;
        enc = aesBlock(block, w);
        for (j = 0; j < 16; j++) { out.push(enc[j]); prev[j] = enc[j]; }
    }
    return out;
}
function argusHeader(query, bodyMD5, ts, nonce, aid, deviceID, installID) {
    var queryBytes = query ? utf8(query) : zeros16(), bodyHash = sm3(bodyMD5), queryHash = sm3(queryBytes);
    var counters = v5Int(1, 1).concat(v5Int(2, 1), v5Int(3, 1), v5Int(7, 0xc792eccc));
    var device = v5Str(1, 'NX551J').concat(v5Int(2, 8196), v5Int(4, 0x80e0d800));
    var bean = v5Int(1, 1077940818).concat(
        v5Int(2, 2), v5Int(3, nonce), v5Str(4, aid), v5Str(5, deviceID),
        v5Str(6, ARGUS_LICENSE_ID), v5Str(7, qvalue(query, 'version_name')),
        v5Str(8, 'v04.04.05-ov-android'), v5Int(9, 134744640),
        v5Bytes(10, [0, 0, 0, 0, 0, 0, 0, 0]), v5Int(11, 0), v5Int(12, ts * 2),
        v5Bytes(13, bodyHash.slice(0, 6)), v5Bytes(14, queryHash.slice(0, 6)),
        v5Bytes(15, counters), v5Str(16, installID), v5Str(20, 'none'),
        v5Int(21, 738), v5Bytes(23, device), v5Int(25, 2)
    );
    var frame, i, plain;
    plain = v5Pkcs7(bean);
    frame = ARGUS_MASK.concat(v5SimonEncrypt(plain), ARGUS_TAIL);
    for (i = ARGUS_MASK.length; i < frame.length; i++) frame[i] = (frame[i] ^ ARGUS_MASK[i % ARGUS_MASK.length]) & 255;
    frame.reverse();
    frame = v5Pkcs7(frame.concat([0x61, 0x6f]));
    frame = aesCbcRaw(frame, ARGUS_AES_KEY, ARGUS_AES_IV);
    return b64([0xf2, 0x81].concat(frame));
}
function v5Rotl64(a, n) { return rol64(a, n); }
function v5Rotr64(a, n) { return rol64(a, (64 - (n % 64)) % 64); }
function ladonHeader(ts, nonce, aid) {
    var seed = le32(nonce), digest = md5(seed.concat(utf8(aid))), hexKey = '', keys = [], i, j;
    var k, pending, x, plain, at, a, b, rk;
    for (i = 0; i < digest.length; i++) {
        hexKey += '0123456789abcdef'.charAt(digest[i] >> 4) + '0123456789abcdef'.charAt(digest[i] & 15);
    }
    hexKey = utf8(hexKey);
    k = u64leBytes(hexKey, 0);
    pending = [u64leBytes(hexKey, 8), u64leBytes(hexKey, 16), u64leBytes(hexKey, 24)];
    for (i = 0; i < 34; i++) {
        keys[i] = k;
        x = p_xor(p_add(v5Rotr64(pending[0], 8), k), [0, i >>> 0]);
        pending = [pending[1], pending[2], x];
        k = p_xor(x, v5Rotl64(k, 3));
    }
    plain = v5Pkcs7(utf8(String(ts) + '-' + ARGUS_LICENSE_ID + '-' + aid));
    for (at = 0; at < plain.length; at += 16) {
        a = u64leBytes(plain, at);
        b = u64leBytes(plain, at + 8);
        for (j = 0; j < 34; j++) {
            rk = keys[j];
            b = p_xor(rk, p_add(a, v5Rotr64(b, 8)));
            a = p_xor(b, v5Rotl64(a, 3));
        }
        u64writeLE(plain, at, a);
        u64writeLE(plain, at + 8, b);
    }
    return b64(seed.concat(plain));
}
function zeros16() {
    var out = [], i;
    for (i = 0; i < 16; i++) out[i] = 0;
    return out;
}
function rnd31() { return rnd32() & 0x7fffffff; }
function qvalue(query, name) {
    var parts = String(query).split('&'), i, eq, k, v;
    for (i = 0; i < parts.length; i++) {
        eq = parts[i].indexOf('=');
        if (eq < 0) continue;
        k = parts[i].substring(0, eq);
        if (k === name) {
            v = parts[i].substring(eq + 1).replace(/\+/g, ' ');
            try { return decodeURIComponent(v); } catch (_) { return v; }
        }
    }
    return '';
}
/* ---------------------------------------------------------------- Hongguo HTTP identity */
var HG_AID = 8662, HG_VCODE = 73932, HG_VNAME = '7.3.9.32';
var HG_REG_HOST = 'log5-applog-lq.fqnovel.com';
var HG_REG_PATH = '/service/2/device_register/';
var HG_EMOJI_MAP = {"[微笑]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/54a0f69dc150401a85ba8c20c1a05db1?lk3s=343af0a2&x-expires=2113059600&x-signature=3IDBhfn7ceSJvVvqDaR2opF9QHw%3D&from=876277922","[色]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/27a1d35dea9748ac8c14f6c2c9829965?lk3s=343af0a2&x-expires=2113059600&x-signature=td9WhNWsouSVIpb6jlqBXwzF7KA%3D&from=876277922","[发呆]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/88ebe7b3f2e24729aa4de3ff33ae5731?lk3s=343af0a2&x-expires=2113059600&x-signature=v1QjBRskMplGLB7qF7vRKDsNNL8%3D&from=876277922","[酷拽]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/0fac43466165409a805b3b6e3547ccef?lk3s=343af0a2&x-expires=2113059600&x-signature=676fPLO7wC%2B%2BGpu%2FqI9YbznDwdw%3D&from=876277922","[抠鼻]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/accde8fa9fe04c5e8fa3f25d1ddb5584?lk3s=343af0a2&x-expires=2113059600&x-signature=Si0asuwG0oo5ibjXqzwSpb%2BQ254%3D&from=876277922","[流泪]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/2d8dc1e2bb8a417cab4130df2d10e478?lk3s=343af0a2&x-expires=2113059600&x-signature=a6l5cCTZHsaYHn%2FjJN1mM6Z0VQw%3D&from=876277922","[捂脸]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/357ac72b9b6449f7bd3005ff66678822?lk3s=343af0a2&x-expires=2113059600&x-signature=1uZSwnRMD9Qqrye%2Fbr9Nr7ykBS8%3D&from=876277922","[发怒]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/156352b6879b4b5f96fd80434ff72c8e?lk3s=343af0a2&x-expires=2113059600&x-signature=toqIi1n0bIPfZw7DJcIaib%2FZ02Q%3D&from=876277922","[呲牙]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/17bc9c4501784279b8e7d886832b0f28?lk3s=343af0a2&x-expires=2113059600&x-signature=Ozf9QQZDKGi06MV917vsdS2RHkM%3D&from=876277922","[尬笑]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/96744c9a302345d1b14d7e0a9951c7b9?lk3s=343af0a2&x-expires=2113059600&x-signature=nu%2BY%2F%2F8Pb6ugXD1jv%2FZHaQvcfVQ%3D&from=876277922","[害羞]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/d05cee2608fe4f998fef3f90de9466df?lk3s=343af0a2&x-expires=2113059600&x-signature=aNkBbdFGyzi5Cj%2B3wzCSBiURztM%3D&from=876277922","[调皮]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/a921fa28653043c1bbf162abe017c99a?lk3s=343af0a2&x-expires=2113059600&x-signature=uGiFsOKmdbdzSoT7DzcZ8I7ICyU%3D&from=876277922","[舔屏]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/d99bd102d422484188b98e8889c0c330?lk3s=343af0a2&x-expires=2113059600&x-signature=6z%2FxfLT6Uz4cN82w3UoSfUFtXuI%3D&from=876277922","[看]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/87c2ae45679c4cc4a35bd7182fd76935?lk3s=343af0a2&x-expires=2113059600&x-signature=kcpykeV8AcIQMFoBSKm%2BqKUyJaY%3D&from=876277922","[爱心]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/427b632213784532a4076c3b0ab269fb?lk3s=343af0a2&x-expires=2113059600&x-signature=PINKoP1y9pCeMeU8Jhf94m261e0%3D&from=876277922","[比心]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/75b4e7e2405447959578f54d87811e35?lk3s=343af0a2&x-expires=2113059600&x-signature=2f3jZ5h%2FX7x8oa2u7D0IOvRO7Pw%3D&from=876277922","[赞]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/1a09f79a0e7e433eb2bc143c9f026d65?lk3s=343af0a2&x-expires=2113059600&x-signature=200xdmHLX9BNP2NPeCotqB%2BQ5hM%3D&from=876277922","[鼓掌]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/15d1258bec8e4c9ea9687f1134bd5f65?lk3s=343af0a2&x-expires=2113059600&x-signature=5rHzTP%2BbgpmRyD4BXemr%2FXee9D0%3D&from=876277922","[感谢]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/fabab8b14ec64f669283287a4b7041cb?lk3s=343af0a2&x-expires=2113059600&x-signature=v02HOwdNuoIWg9dWItgoONK9lTk%3D&from=876277922","[抱抱你]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/299f50b8f96640d5b349cc6cb4a76030?lk3s=343af0a2&x-expires=2113059600&x-signature=eoJXLLfsHFJh1FM8wj%2Fk4r6t%2BpU%3D&from=876277922","[玫瑰]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/683fcd46faf148af99c90e36ccc4c013?lk3s=343af0a2&x-expires=2113059600&x-signature=ixCVE7vfL0cSwYQjHXBZVaVztJw%3D&from=876277922","[尴尬流汗]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/160eca1320584e2e87122e7d7ba72a53?lk3s=343af0a2&x-expires=2113059600&x-signature=pZCjTaVCi1Bsw5BHEiQibngegjE%3D&from=876277922","[戳手手]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/4268c0b885ec4eae8e95dab8635ca215?lk3s=343af0a2&x-expires=2113059600&x-signature=sbrDUYeO61ex51DVV6jbvHJOEyY%3D&from=876277922","[星星眼]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/007064f99b694041a1890e52ff8c5768?lk3s=343af0a2&x-expires=2113059600&x-signature=F0t%2Fm6b7nESwevYN16ZnQpfpQn8%3D&from=876277922","[杀马特]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/ed5fb68598cf4741b3e7f2affd825650?lk3s=343af0a2&x-expires=2113059600&x-signature=LxuZ2tbM%2BNVtcGBizE%2BMwrKX6Y4%3D&from=876277922","[黄脸干杯]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/a0a1e35991334532b142572d93f38ac5?lk3s=343af0a2&x-expires=2113059600&x-signature=ZvNi7HNqZk9WlRWDhMOgvzJKwxQ%3D&from=876277922","[抱紧自己]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/c0cf6b7d6a144b68b6045fd92bfe9fe2?lk3s=343af0a2&x-expires=2113059600&x-signature=tQD5Yhf%2BNZ2JXOU5TJVUVcp6VnA%3D&from=876277922","[拜拜]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/36cf73734e9c49d48b3e9a5bbe2affaf?lk3s=343af0a2&x-expires=2113059600&x-signature=dt6toEh%2BclRpjuqHiUBhZinSGFY%3D&from=876277922","[热化了]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/2cffc18234074d20acb0c6334c76f04a?lk3s=343af0a2&x-expires=2113059600&x-signature=0Yjtf0bk7XMDUwz3LSyRnOuRttg%3D&from=876277922","[黄脸祈祷]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/3f67722d0c694372b7023deda01bd91c?lk3s=343af0a2&x-expires=2113059600&x-signature=qWx3YLnnvSajdX7139ZBGRBi3yo%3D&from=876277922","[懵]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/dbd68a1183b344648759f5971cbc6238?lk3s=343af0a2&x-expires=2113059600&x-signature=7sl88iC4qzMepQGJhV71cVZpGcY%3D&from=876277922","[举手]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/3c34da0d65db47c6933e6b66cc17e5aa?lk3s=343af0a2&x-expires=2113059600&x-signature=sh2hrIO43qhA%2FmGa5f3O6HwfefE%3D&from=876277922","[加功德]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/49b00fcf022d4c36ba86bb19c7358ec6?lk3s=343af0a2&x-expires=2113059600&x-signature=1J%2BD23mwUIJU603KXjfEJi0RunQ%3D&from=876277922","[摊手]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/6ffc70d8850b4e5eb6c7a5aa9e7b1782?lk3s=343af0a2&x-expires=2113059600&x-signature=7t1k5o%2BUZLpO%2BDIoU648M9etqMM%3D&from=876277922","[无语流汗]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/67f5a31e2895499dbfff97ff81efb0f8?lk3s=343af0a2&x-expires=2113059600&x-signature=OnTOj5xfYq2PcpKYO%2BFOthnv5vE%3D&from=876277922","[续火花吧]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/1da1cd2598ba48a78cf07dc7eea09338?lk3s=343af0a2&x-expires=2113059600&x-signature=vPtA%2FPB5tVlvunhFyhL8BGtUD4o%3D&from=876277922","[点火]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/3bb9834bd95d4a5ba305ca2d788bd62e?lk3s=343af0a2&x-expires=2113059600&x-signature=kDLPCUWvsEW58Dh1s2yBi16TYL8%3D&from=876277922","[哭哭]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/c380b32e707b43a2967ee7b492771c0f?lk3s=343af0a2&x-expires=2113059600&x-signature=o6rB0vCBWIOCss6g%2BFZw06DsPLA%3D&from=876277922","[吐舌小狗]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/e4fb11ce2e2b432483ef58e058be6e0d?lk3s=343af0a2&x-expires=2113059600&x-signature=bX47FvPpDIoOpT5dE1PcKcxkvPY%3D&from=876277922","[送花]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/ff736698b03446d19ae05cbd6cc45256?lk3s=343af0a2&x-expires=2113059600&x-signature=dCTQXAkX83UfJaN1y6EAaMpUzrI%3D&from=876277922","[爱心手]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/7f50f1d4d0c74571b1a60eba9b41a4d7?lk3s=343af0a2&x-expires=2113059600&x-signature=7zxfdLvoP%2FCcmvcxBhpTX2co2uo%3D&from=876277922","[贴贴]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/c3dee11223784da3a2ed524d94bb2ce8?lk3s=343af0a2&x-expires=2113059600&x-signature=KHMiRGkQfkrk88BcqQErK2D9YMk%3D&from=876277922","[灵机一动]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/801127f060844405b0f5e00bd01cb8ba?lk3s=343af0a2&x-expires=2113059600&x-signature=XILKbVHHTlA0bqraXX36dfv%2BzN4%3D&from=876277922","[耶]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/f00c1c8054ff41768994256236d305b1?lk3s=343af0a2&x-expires=2113059600&x-signature=%2BA0XtC2CUdF4RJCC4iF4%2F88CqJA%3D&from=876277922","[打脸]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/d00f39c3d5d54144a395ad4d7f8d4489?lk3s=343af0a2&x-expires=2113059600&x-signature=PDJbH79MInGcaMiyyPjJ6Iv7j4c%3D&from=876277922","[大笑]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/ce993ad237174993a2ed8de550a63772?lk3s=343af0a2&x-expires=2113059600&x-signature=jrbi%2BLFvB1NIbNRt8nLbF5uappA%3D&from=876277922","[机智]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/ca113e21412d4609ae38032b3befddb9?lk3s=343af0a2&x-expires=2113059600&x-signature=Q4t39A7Wr0WuYjxPZQT8hugwHac%3D&from=876277922","[送心]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/72211d3eadb64791a967f43ab340a55a?lk3s=343af0a2&x-expires=2113059600&x-signature=Z%2B%2FZacJo1yx3mQG4X5uLdod72DI%3D&from=876277922","[666]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/11a083f1a213461f859370ccbce074df?lk3s=343af0a2&x-expires=2113059600&x-signature=hYRPIuwH4MD3LaTJl1LqlzPg7Uo%3D&from=876277922","[闭嘴]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/d32f14b5edfd4489a4ea736a8ad39741?lk3s=343af0a2&x-expires=2113059600&x-signature=hwsTDJzU%2Fp0zJGUpWpJmd2So7D4%3D&from=876277922","[来看我]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/27059cc0891649a8b2b0860b5b08f540?lk3s=343af0a2&x-expires=2113059600&x-signature=chPcZ69TPqZwflxo258LLj02P1s%3D&from=876277922","[一起加油]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/632214f7625a41ec8b558961929153f8?lk3s=343af0a2&x-expires=2113059600&x-signature=9cM3r69LvD7RFUtxHqRrf2PCPb4%3D&from=876277922","[哈欠]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/8ef4e9f6ef36449dab4c5ecde36f7d6b?lk3s=343af0a2&x-expires=2113059600&x-signature=rDRKLPeWYgYFObVcKHNurtUFroU%3D&from=876277922","[震惊]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/7181d20e807f4c5787f484531d1d8468?lk3s=343af0a2&x-expires=2113059600&x-signature=4Rulqc2fM76YcbUZ9Sb8yOD7a30%3D&from=876277922","[晕]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/2af8cb49d2854197b7dd9b87f9dd106b?lk3s=343af0a2&x-expires=2113059600&x-signature=1fzdoVxygSxOqMm%2BAFWTAh2QB7g%3D&from=876277922","[衰]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/aa5c7f4a1d0c430a94934287cacd3c17?lk3s=343af0a2&x-expires=2113059600&x-signature=c5CTRF82sNgoazNFluJt5u2rkVc%3D&from=876277922","[困]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/23cdce75a6d64bd8bb7ff87037db1be0?lk3s=343af0a2&x-expires=2113059600&x-signature=0AH7YPDhMNokhhrdgA0tNeyYJKs%3D&from=876277922","[疑问]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/9ea78ef420fa4bf1b7e544a01e75b830?lk3s=343af0a2&x-expires=2113059600&x-signature=btaZA1KEn6dw8t1CgMH3aL%2BYhcI%3D&from=876277922","[泣不成声]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/7fb67c323a0d410ea5573d4825e347eb?lk3s=343af0a2&x-expires=2113059600&x-signature=hiYhAp2Wlrq0qp2B9tqwFthupPo%3D&from=876277922","[小鼓掌]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/8f19f0db21324c7f9ce7b2dca984a309?lk3s=343af0a2&x-expires=2113059600&x-signature=k6FnoBTKSQ3%2FlNRoTvRMSw8Np4k%3D&from=876277922","[大金牙]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/b94090121f3e4549a3bee84e00515ed0?lk3s=343af0a2&x-expires=2113059600&x-signature=ab9UOEzqhffcH9Mmfmn1nnhTVIM%3D&from=876277922","[偷笑]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/817c931baafa4d06a120a8d67973b6f0?lk3s=343af0a2&x-expires=2113059600&x-signature=Jtavnoy5A%2Fm47tkfLNvyFFNo52g%3D&from=876277922","[石化]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/88746458dcbd47b1aa801e3823e6c9a2?lk3s=343af0a2&x-expires=2113059600&x-signature=oco0KmnvcZXroRqncx7Fn6myjSA%3D&from=876277922","[思考]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/c3e345069adf42f58036c349ecc20a00?lk3s=343af0a2&x-expires=2113059600&x-signature=eqpVJqN84gWyRWkyiRoorCiee6w%3D&from=876277922","[吐血]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/331299e25af844a38800ec75d8dd0a16?lk3s=343af0a2&x-expires=2113059600&x-signature=s9d1U5DNuLjdpxHPYWfr8%2Fxldow%3D&from=876277922","[可怜]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/1369a30daa7d45d6b3fa5ab241938fd2?lk3s=343af0a2&x-expires=2113059600&x-signature=RXeAetvjpL468MrmCHoPvmF6LOw%3D&from=876277922","[嘘]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/7c02d77ba7b44cfda223941529ccb2e6?lk3s=343af0a2&x-expires=2113059600&x-signature=IhN%2BVdz4Yluh7ok8WCBFxkxvVns%3D&from=876277922","[撇嘴]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/784ef77ac9de4e4990a607166856cd38?lk3s=343af0a2&x-expires=2113059600&x-signature=60dBtAjPD6nDHvzpdXy5stiHlf4%3D&from=876277922","[笑哭]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/e4f0c86449754bab8ae2cefe6317ceee?lk3s=343af0a2&x-expires=2113059600&x-signature=yhZSxNgEYsG%2FdQN6NfPK3xS3uA8%3D&from=876277922","[奸笑]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/6ac6247beb3a41d9b9e0e982e0225506?lk3s=343af0a2&x-expires=2113059600&x-signature=o04lGBYBzjsMSi3y%2BJpaH2C%2BrK4%3D&from=876277922","[得意]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/b1b52b6e940a4ef8907819eb8e871c21?lk3s=343af0a2&x-expires=2113059600&x-signature=pirNski6nGYmEyVieDk9gpzglG0%3D&from=876277922","[憨笑]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/fceeae50c04b4343b44055ba9f9bb1a3?lk3s=343af0a2&x-expires=2113059600&x-signature=cmXNxWfOmsjjQ1S%2BIr6lQMHMnnQ%3D&from=876277922","[坏笑]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/eab59a94674f40358b412586f148aac6?lk3s=343af0a2&x-expires=2113059600&x-signature=Tfz98%2BH4Yhq4N3jHOGA2%2BVBj%2FJ8%3D&from=876277922","[抓狂]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/e7ffd9db28e3455195872ebf666d2c66?lk3s=343af0a2&x-expires=2113059600&x-signature=8YAHoLRcNGXjESnwneaNuApVIPo%3D&from=876277922","[泪奔]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/20dbe8334dd64d028f943abc2ccde4d9?lk3s=343af0a2&x-expires=2113059600&x-signature=z9RUjQ6h10PotjDbhCT11ZNk%2FJ0%3D&from=876277922","[钱]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/9a45bb9c0b8a4963b858846b079cfe2f?lk3s=343af0a2&x-expires=2113059600&x-signature=48Qg7LjR8X0Eh9SiXEsKkMdV%2FXo%3D&from=876277922","[恐惧]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/c12d025f50a047c2b064ce5f1a196f94?lk3s=343af0a2&x-expires=2113059600&x-signature=Wjcw%2Bhg5%2FL3uM9rfpXqzsMFhFlU%3D&from=876277922","[愉快]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/62266cefe5fe4422aceaeaeed9072b3b?lk3s=343af0a2&x-expires=2113059600&x-signature=qEKX1TVv0mu4HozYE36fTL8L6Ts%3D&from=876277922","[快哭了]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/79df79563eaf424e9eb7a26558236ff7?lk3s=343af0a2&x-expires=2113059600&x-signature=l%2FzqXxs6RtWuQJ5Is8DsJpy7XNQ%3D&from=876277922","[翻白眼]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/0e40da06368145848f7585edc937f34e?lk3s=343af0a2&x-expires=2113059600&x-signature=BSxYd%2FtR4QbpdBZUI1HcitPvvR8%3D&from=876277922","[互粉]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/cb46843009fe47808953af2c9ab2fb9a?lk3s=343af0a2&x-expires=2113059600&x-signature=cL7JrFJNiyiuQQ%2Bp14H1PiWkw04%3D&from=876277922","[我想静静]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/95d5d919b99c43f29d2fbc660ec873f0?lk3s=343af0a2&x-expires=2113059600&x-signature=po6Pom7OYRBFBb2%2Bz48kOTlUu94%3D&from=876277922","[委屈]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/2f7509f2cbe248889f279d19ea3fd649?lk3s=343af0a2&x-expires=2113059600&x-signature=Vr8c6BKSQsfT%2BlkZaasV4DvKdzg%3D&from=876277922","[鄙视]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/5c13cbb44f334122a9cd7cf4bcc6598e?lk3s=343af0a2&x-expires=2113059600&x-signature=QQUV19xhS4lwCfH18cSa6gWj43M%3D&from=876277922","[飞吻]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/6dcb7560c1c84d45b4abe2cb37ae7afb?lk3s=343af0a2&x-expires=2113059600&x-signature=QRHpwfNqq4yk5JR3%2B7FLk0PjdNQ%3D&from=876277922","[再见]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/cae63f89c3eb478f8d1cca893b1b1a0c?lk3s=343af0a2&x-expires=2113059600&x-signature=9JFk8rm1GRy9z3RB1ShUoRXGjGM%3D&from=876277922","[紫薇别走]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/1d921b6eff48473f872fa7d278d26926?lk3s=343af0a2&x-expires=2113059600&x-signature=TUn%2B7SslN5hORk%2FLNrJyBD3gB7g%3D&from=876277922","[听歌]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/82bed7a3182b4c6db21ca39417359fa1?lk3s=343af0a2&x-expires=2113059600&x-signature=iOp2cki3cslAGgdRuDrfm2vzyQo%3D&from=876277922","[求抱抱]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/de99b54c6be24f73a5aaef8366a55e99?lk3s=343af0a2&x-expires=2113059600&x-signature=1bd24kttU%2F%2BKRcsHfqKgz9Eg750%3D&from=876277922","[绝望的凝视]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/19f6a9449e714d85bb393794daaf6d58?lk3s=343af0a2&x-expires=2113059600&x-signature=A%2Bw6ov58V9fFBkl9F7v8hhcUiZY%3D&from=876277922","[不失礼貌的微笑]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/b7b842ba92e14fb8a8f328f25db91276?lk3s=343af0a2&x-expires=2113059600&x-signature=Q7Tz9deAt6IuaFPp6MrkPDnNi8s%3D&from=876277922","[不看]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/626f19e473d94e95b21b67f098599281?lk3s=343af0a2&x-expires=2113059600&x-signature=sUAFW%2FfbDqw7KIGWX6pqEus0bUw%3D&from=876277922","[裂开]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/e8c40bd4201e4afda065c55688971a2f?lk3s=343af0a2&x-expires=2113059600&x-signature=rBlYUX5xKMn%2BvuZagTGX8pBQxls%3D&from=876277922","[干饭人]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/0b0adfdffaea4c62a73302ae44d67a66?lk3s=343af0a2&x-expires=2113059600&x-signature=afG7XhVtCBmNnIGNZfFA3JudssQ%3D&from=876277922","[庆祝]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/9c1325e3650a4a4d96d8e299406d9d68?lk3s=343af0a2&x-expires=2113059600&x-signature=MrOiGTcSpuV4ERqd5XxUMfAeVCU%3D&from=876277922","[吐舌]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/e577535321324e68a0cc8fcff1a2f421?lk3s=343af0a2&x-expires=2113059600&x-signature=QrUx4fIYNmuMMidoaLNV3RGt7RU%3D&from=876277922","[呆无辜]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/98c368cc39b74b94bf7923b6d9c479b9?lk3s=343af0a2&x-expires=2113059600&x-signature=aWaAVaiRuhZCjQN6t3pL4dELBlo%3D&from=876277922","[白眼]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/a9d1ba597042412f9275369807147bee?lk3s=343af0a2&x-expires=2113059600&x-signature=fd8KsYVB3j6%2BhCrFYe4dTV3cg3Y%3D&from=876277922","[猪头]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/4296ea156ee6479e9ad5c1381ec73cca?lk3s=343af0a2&x-expires=2113059600&x-signature=DIII4NIMPRSZX86iSCsTK5zFFKQ%3D&from=876277922","[冷漠]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/ba1d020f28a749e388fb1d15e52ac4ae?lk3s=343af0a2&x-expires=2113059600&x-signature=PubiSdVraHfxkhhP%2FmVNNyMRcnE%3D&from=876277922","[暗中观察]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/3cf77301823a4e969cc4c0a04d245f3d?lk3s=343af0a2&x-expires=2113059600&x-signature=xwOSIiT6tG%2BM%2FdpmYpf0Uupa1FM%3D&from=876277922","[二哈]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/2ddc8ae48fae4a4fb3767f666bb79d95?lk3s=343af0a2&x-expires=2113059600&x-signature=pOJZSiI6PlXiucsXO748qOcQiFM%3D&from=876277922","[菜狗]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/62baecf5a0084194ac383d3d199ab597?lk3s=343af0a2&x-expires=2113059600&x-signature=Cvz8c3KE0KvfapkJ%2Ftk7Phk7jOY%3D&from=876277922","[黑脸]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/b96c76ac689f44d09537583ca2357672?lk3s=343af0a2&x-expires=2113059600&x-signature=Sz6D7CuQLwSV2jD0KgD07f89y%2FU%3D&from=876277922","[展开说说]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/30f0c01ef9d24144a8ae05351485fe18?lk3s=343af0a2&x-expires=2113059600&x-signature=LRw6D3OaomzzFGtISiPPvolaWrU%3D&from=876277922","[蜜蜂狗]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/d336f83b827b407d872bc48861a44c70?lk3s=343af0a2&x-expires=2113059600&x-signature=7CkECsG%2BhYtKedPTZSupW3T8Au4%3D&from=876277922","[柴犬]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/764a5db2a67242c189f5fdabb1c75648?lk3s=343af0a2&x-expires=2113059600&x-signature=FRWtJmFX02U9n%2FWD9oIa0banSW4%3D&from=876277922","[摸头]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/10790e118cbc4d13b48cdc19c1eecb96?lk3s=343af0a2&x-expires=2113059600&x-signature=hI8CkjM1qDCNALDLTB99xK0RTEs%3D&from=876277922","[皱眉]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/d143738426054c9f88657ee97b779643?lk3s=343af0a2&x-expires=2113059600&x-signature=uSuqtXGXENecwclD7u30G3ghuaw%3D&from=876277922","[擦汗]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/0f7be11419c44d1ab158bbafa666101c?lk3s=343af0a2&x-expires=2113059600&x-signature=hlWgw5aKlg04bt36%2B0s%2FmvDd%2BuU%3D&from=876277922","[红脸]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/15efff0277f74e5b9e2b12c984eac159?lk3s=343af0a2&x-expires=2113059600&x-signature=KaZJxOFyI74SUoClDffrwdmq3HM%3D&from=876277922","[做鬼脸]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/e8d099b1dc5b41b0b8535b47747a94f4?lk3s=343af0a2&x-expires=2113059600&x-signature=RX243FtBYxJDSHiSlcMfzczX7hk%3D&from=876277922","[强]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/0b815bcdb647471b9281e3105d8d6c8e?lk3s=343af0a2&x-expires=2113059600&x-signature=rnmr8JNGtFgMjeuZAUaCLE5kpNY%3D&from=876277922","[如花]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/dd44ccdacbe6444a9515bdca3fb56d5f?lk3s=343af0a2&x-expires=2113059600&x-signature=VKxh7tf%2BGXN8gq%2Bpt%2BFjpYMwZaw%3D&from=876277922","[吐]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/c0157bfb1fc548d097933c039d6952ae?lk3s=343af0a2&x-expires=2113059600&x-signature=LN5mQ0PfnMzgvnaHEOGgiIOQOzk%3D&from=876277922","[惊喜]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/e718e4d7913c4bcf9c49560ff96386e9?lk3s=343af0a2&x-expires=2113059600&x-signature=PW47ITwf2Kfb%2FnX4p9Cx%2FTOCEeA%3D&from=876277922","[敲打]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/8067eb30b0d74ad29c15a8c5c7b11230?lk3s=343af0a2&x-expires=2113059600&x-signature=8n2v5qRz7cdLZryYL0BdaQ0E%2BNA%3D&from=876277922","[奋斗]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/fb3fb08ab5204f2a83086d782944882d?lk3s=343af0a2&x-expires=2113059600&x-signature=t3qh3w8SCmKtSagY3O18%2F3s6KQ0%3D&from=876277922","[吐彩虹]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/0878b09fe3fa4d4a8f47c63748cf7762?lk3s=343af0a2&x-expires=2113059600&x-signature=7j8fvZV3hgN9WRLhLS%2F8Z6kCkgY%3D&from=876277922","[大哭]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/53246f7d51fa42e5b48b99c8074ca607?lk3s=343af0a2&x-expires=2113059600&x-signature=PNfynrtF8UjGvAs7QPScNjcaGMY%3D&from=876277922","[嘿哈]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/af4e2e63b51f4d66a060ff0a42d0098b?lk3s=343af0a2&x-expires=2113059600&x-signature=6HfxF6jncRJWVu9ezm4Npz4Ge1Y%3D&from=876277922","[惊恐]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/fd2f5745edbd4dadb6014096965d1c6c?lk3s=343af0a2&x-expires=2113059600&x-signature=kmX9RW5p4%2BDPjgKkNYMeFTH61lM%3D&from=876277922","[囧]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/4cd5a1e2c43341a9b4ac95ace6ed913e?lk3s=343af0a2&x-expires=2113059600&x-signature=tXDHf9rmepU9rw8UMqOWlPMqtUw%3D&from=876277922","[难过]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/697dc91cd453495d988628058582fed3?lk3s=343af0a2&x-expires=2113059600&x-signature=%2FBkBRY%2BDcDCHOfaGFYdNzmrAAWU%3D&from=876277922","[斜眼]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/63a00ad586eb4f9e81369a7e693b778b?lk3s=343af0a2&x-expires=2113059600&x-signature=EaDB6d3aH1cI6sd8IA%2BSmz8pmC4%3D&from=876277922","[阴险]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/628bc8956092489399730d0c8178de5b?lk3s=343af0a2&x-expires=2113059600&x-signature=MmpChus1ETMLbhuI5SdBETiABzQ%3D&from=876277922","[悠闲]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/989818a338bd4d718f0afc47f7c76a4c?lk3s=343af0a2&x-expires=2113059600&x-signature=upIsi0JFLBDvBu8vMgL8EQUOnE8%3D&from=876277922","[咒骂]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/44802ec1a8bd4ff2aac38cfcf97201cb?lk3s=343af0a2&x-expires=2113059600&x-signature=gS9gVsNAVUVO2lyshdN%2FDM4S96c%3D&from=876277922","[吃瓜群众]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/2e2059714acb489483735cbe63ff7dbc?lk3s=343af0a2&x-expires=2113059600&x-signature=tWnu0c9JteSflaJ2bPolczeY6pw%3D&from=876277922","[绿帽子]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/d23e058bab744349ac636c45e9a3687f?lk3s=343af0a2&x-expires=2113059600&x-signature=KbTKiJB5HYIVz4htC8%2FF12aUHHk%3D&from=876277922","[敢怒不敢言]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/38b34096e69c41119b8d50cfd3a66882?lk3s=343af0a2&x-expires=2113059600&x-signature=6orfWaqwH7E4%2B2581pdoEOkSk90%3D&from=876277922","[求求了]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/3b99deef770044d79182c18a854f4f27?lk3s=343af0a2&x-expires=2113059600&x-signature=Goxpb2n1L9ocd36HGajBrrkeImM%3D&from=876277922","[眼含热泪]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/daf0e01ed3404b8e88898f690533bb76?lk3s=343af0a2&x-expires=2113059600&x-signature=DEwo%2Fw2tqD%2FuARv4R1%2BArFyU9Ek%3D&from=876277922","[叹气]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/d7c541c323de4272acf862f77bb8b8a2?lk3s=343af0a2&x-expires=2113059600&x-signature=5HkKBahHrUCVlifH2Nu%2Bu7XdmJs%3D&from=876277922","[好开心]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/9b931359a63a42f693fdabe5934e95a9?lk3s=343af0a2&x-expires=2113059600&x-signature=jMBcQ8qQdr50GhGcm9x28jke7HA%3D&from=876277922","[不是吧]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/a854fc87af894fddb1e36f97867c8169?lk3s=343af0a2&x-expires=2113059600&x-signature=YI3S%2BTLFZccub%2FGA8VnnkxnNuWQ%3D&from=876277922","[鞠躬]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/93ffc02b07174d15a0d602b7a4cbb87f?lk3s=343af0a2&x-expires=2113059600&x-signature=7NrCWKGPGHRylG6nCfvq%2FLqUldc%3D&from=876277922","[躺平]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/25625ce0678448fc9c556bd1ebcf638c?lk3s=343af0a2&x-expires=2113059600&x-signature=bZ%2BYEvqwKXupye6IlOOYO%2FlgBNg%3D&from=876277922","[九转大肠]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/ea89e25c77dd423d8403d20740f23bb7?lk3s=343af0a2&x-expires=2113059600&x-signature=h6Xe%2FHJIOhvsyW94USkNIAPk3Uo%3D&from=876277922","[不你不想]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/b4845baf417a404488e955464208cc3c?lk3s=343af0a2&x-expires=2113059600&x-signature=AHTen88%2FgpAXRArql6FWz8sHgq8%3D&from=876277922","[一头乱麻]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/db393c6b9bba40f3b37d4e079d1cbf1e?lk3s=343af0a2&x-expires=2113059600&x-signature=uneED%2Br7u4rW6zLB6Kr2sI94Wo0%3D&from=876277922","[kisskiss]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/f971f6f859b24829a15196c5a0738df1?lk3s=343af0a2&x-expires=2113059600&x-signature=BSGco7a4MZ229v5U5btDKts8QSc%3D&from=876277922","[你不大行]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/0f2d07ea48a94bf0a57818056392bb42?lk3s=343af0a2&x-expires=2113059600&x-signature=rJ%2Bn%2FbFHx32u3I7w%2B1Uggl1PQHg%3D&from=876277922","[噢买尬]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/af75834bf58e44c88b1825f85d50b7da?lk3s=343af0a2&x-expires=2113059600&x-signature=1VqsASMIdOkygxQdqCXaYuPjwBo%3D&from=876277922","[宕机]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/561341b97e7844148b6f040241357122?lk3s=343af0a2&x-expires=2113059600&x-signature=LyLteIT1ssOHzPBSzM4UlVqizxQ%3D&from=876277922","[苦涩]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/e72ce46a6ab640b38c7686f4b77fb7e4?lk3s=343af0a2&x-expires=2113059600&x-signature=QwjKcDvQPFOO4cLHYC3%2B18YGKB4%3D&from=876277922","[逞强落泪]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/67b9bcd2e1d64888bf57fa433e5b4717?lk3s=343af0a2&x-expires=2113059600&x-signature=SeUA2SZEWC3d1oqn8ViOsqpFfYE%3D&from=876277922","[求机位-黄脸]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/66e8109018b64af1b87ce68ff2bfc18e?lk3s=343af0a2&x-expires=2113059600&x-signature=4uisoP5%2F9PbweATlfkl5T7HfCVo%3D&from=876277922","[求机位3]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/ec3d99650c114cb49f22cda9ce06d25f?lk3s=343af0a2&x-expires=2113059600&x-signature=UJNFsWdx4EN1aNR5Mqe1L2aY82I%3D&from=876277922","[点赞]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/8e7e1b35d32b4623a0240552dc784b0f?lk3s=343af0a2&x-expires=2113059600&x-signature=Vaa3ZduhTRFN3KSE%2BWFZ0YVqM8w%3D&from=876277922","[精选]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/8d72402dd91a4a3a8cf4591b266ddb14?lk3s=343af0a2&x-expires=2113059600&x-signature=QQkUWoN1UiWjg54YaUN4LNmX9b0%3D&from=876277922","[强壮]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/41a493d326e7475fb8f1ef0c614dbf25?lk3s=343af0a2&x-expires=2113059600&x-signature=xjO4O5TB8mTgAz38%2FvhxaC%2BqODI%3D&from=876277922","[碰拳]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/2bba2a8b361e467288d796c1581fec60?lk3s=343af0a2&x-expires=2113059600&x-signature=9VQWy7TbSVN%2Fy4ZLdK5rXdOldFg%3D&from=876277922","[OK]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/28dd2b330ea74d4cac2388f617177fe1?lk3s=343af0a2&x-expires=2113059600&x-signature=%2F7vgP8L9hL1QWZIRDxQ%2Bad4Vf28%3D&from=876277922","[击掌]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/d3f83268e073468fbe8759638beb42ef?lk3s=343af0a2&x-expires=2113059600&x-signature=BzuRsfTFpeG2xxVkrynUrbtLzNk%3D&from=876277922","[左上]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/cf670dd2a4c2487181ee834aa0b048fa?lk3s=343af0a2&x-expires=2113059600&x-signature=U%2FSfFaiBlDz00mK6hi0QSmr3pJ0%3D&from=876277922","[握手]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/4550a48b841144d7b37fff3d02ec8a25?lk3s=343af0a2&x-expires=2113059600&x-signature=ThLQOuYgz%2Bi%2FnW9wNl7hY9nhBFY%3D&from=876277922","[抱拳]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/5c6a7e331b7441ecb615e0adab43935a?lk3s=343af0a2&x-expires=2113059600&x-signature=BguRJPMnj%2Foqc%2By7ISztqcJNmcE%3D&from=876277922","[勾引]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/6db49f314c1d4754a8205c3231edd396?lk3s=343af0a2&x-expires=2113059600&x-signature=LOr19Vxg0Oj%2BcgJYCFTt3ASfaNs%3D&from=876277922","[拳头]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/5bede8c4134b4be798c924faee784650?lk3s=343af0a2&x-expires=2113059600&x-signature=HXjGIgoupn6nA8N1ZYuXxiLdKns%3D&from=876277922","[弱]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/5028f8d3638a488b987008c384745afc?lk3s=343af0a2&x-expires=2113059600&x-signature=GGm4wYWE5BGnekAyxWRy8z4ye7A%3D&from=876277922","[胜利]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/85abaf2fa4b940879a7b3bfdb45c3299?lk3s=343af0a2&x-expires=2113059600&x-signature=2WqwA1MzZUPMewfUi%2BPPruhzdPA%3D&from=876277922","[右边]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/11aadc9ed7b643279c38f94e8ed347c0?lk3s=343af0a2&x-expires=2113059600&x-signature=esBIgBCxORCwjktrMVtMgl4dz7U%3D&from=876277922","[左边]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/bed344e70c214bf281db6a7944ef909a?lk3s=343af0a2&x-expires=2113059600&x-signature=rjOS6FHLFh1m062teC71f%2BwGKUg%3D&from=876277922","[嘴唇]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/b1b3824e7b6c482b8d52b1c3b5577849?lk3s=343af0a2&x-expires=2113059600&x-signature=gZ6mWp%2F5Sc0mCs9Mnv178KUp9Yc%3D&from=876277922","[心碎]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/371bb866809f454597ef538f604bd25a?lk3s=343af0a2&x-expires=2113059600&x-signature=WtdbZrhvZRPVNb5kdslXqmkhlRA%3D&from=876277922","[凋谢]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/c93a47ad594b4be3a8c288aff0d7543b?lk3s=343af0a2&x-expires=2113059600&x-signature=17sFh%2BamqRbiEBdPigewQY%2F6cM4%3D&from=876277922","[愤怒]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/6dd1d010b5fd4f5197c1ecad3ce6796b?lk3s=343af0a2&x-expires=2113059600&x-signature=DCUeiU%2FxKe6q1TsswFttGwwqFkw%3D&from=876277922","[垃圾]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/d7d09280091445aabfd912bcca4d9a89?lk3s=343af0a2&x-expires=2113059600&x-signature=JVeGlG2Jf%2Fgtd1yHR0fycD60uJg%3D&from=876277922","[啤酒]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/a8ae1c4c2e0f467dbff1ba0964e0175d?lk3s=343af0a2&x-expires=2113059600&x-signature=niJEW%2FbU5lnYrZ%2Bnsjb8L%2FpgUoA%3D&from=876277922","[咖啡]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/dcbcf5d7ca07490a950a37ff66a5be74?lk3s=343af0a2&x-expires=2113059600&x-signature=DwwhpDk0DmEfHd%2BXoIn0JKJWm2g%3D&from=876277922","[蛋糕]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/1153a12fbb514977b3a5349d3dcc509b?lk3s=343af0a2&x-expires=2113059600&x-signature=VtVxMdItSpEnGLKG2EcclfvM%2FPE%3D&from=876277922","[礼物]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/e8e086e0f6544f9b87117abebd96e840?lk3s=343af0a2&x-expires=2113059600&x-signature=8tYBG%2FRYP%2F0AL9gs%2BuLU8Pivg9Y%3D&from=876277922","[撒花]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/8cefd1b8c16b412298657b6e1d81f8ab?lk3s=343af0a2&x-expires=2113059600&x-signature=vKUdQ60WvpFeHOKWZX4GNzmgMy4%3D&from=876277922","[加一]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/496076e82fd74be793ab16d2940e8f8c?lk3s=343af0a2&x-expires=2113059600&x-signature=TVYAdsJt6ktDlhUzRpM5WykrHZc%3D&from=876277922","[减一]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/ffc25006163e4ecfa70968744d1be61e?lk3s=343af0a2&x-expires=2113059600&x-signature=LuLl5FT4XuIgnetqL%2BefnwBBfrM%3D&from=876277922","[okk]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/9309aa3f9bed475b88538346f56fc6e6?lk3s=343af0a2&x-expires=2113059600&x-signature=cA9ic39pKax4oNt%2FptdYLKKuCvU%3D&from=876277922","[V5]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/cddffb522b2d421d81eb9da0f7f3cbb1?lk3s=343af0a2&x-expires=2113059600&x-signature=e6LMCGmoooOSfZx6aUklULxgDz0%3D&from=876277922","[绝]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/f1e1a02468b7420c841733c780ec2576?lk3s=343af0a2&x-expires=2113059600&x-signature=%2BdpmQGc7N9xLTvSaidl4gRmgYtU%3D&from=876277922","[给力]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/5387fc1361634b579946fbac7c4ea5f4?lk3s=343af0a2&x-expires=2113059600&x-signature=5mz8oFQHmLp1%2FQPl0vUwhkbMkzc%3D&from=876277922","[红包]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/3e78d79aa4964404bb78b445f34c78fd?lk3s=343af0a2&x-expires=2113059600&x-signature=XoYpaGAbSQ3ubhuaz2WWjYsH2G8%3D&from=876277922","[屎]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/eae0730620d644bdbb91985bd9cfff4e?lk3s=343af0a2&x-expires=2113059600&x-signature=ofzfa66EexddcF9qisJaaUTWK8Q%3D&from=876277922","[发]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/ee4f3e944a62429e8e963bd187d00536?lk3s=343af0a2&x-expires=2113059600&x-signature=nMbKzHehL7fKFIgZTDV43QAIfQA%3D&from=876277922","[18禁]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/40724dd5538c474693ec54d34a14c613?lk3s=343af0a2&x-expires=2113059600&x-signature=N73eyQeHv6PBlZFQMnwr0FZ5Alg%3D&from=876277922","[炸弹]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/a309a1e9a10049d88b1c9848f5f7b287?lk3s=343af0a2&x-expires=2113059600&x-signature=0ZIIWgyzMD%2B3clDmHBiwDadBfH4%3D&from=876277922","[西瓜]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/39ca333313da4187bd5651a5404aed26?lk3s=343af0a2&x-expires=2113059600&x-signature=3K0r5SgHMFKEa87dyqHTXGb54p8%3D&from=876277922","[加鸡腿]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/1391aac43d004af986f2202f43253f94?lk3s=343af0a2&x-expires=2113059600&x-signature=aCcucPAvQ4qrTQEebqXklhHYSCg%3D&from=876277922","[握爪]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/966210d6153146e8b58686aa1cc763ca?lk3s=343af0a2&x-expires=2113059600&x-signature=JCPeYoSy97mZ53XTgZxPZj6G20I%3D&from=876277922","[太阳]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/5c9e5b67fc524f14b4ae49b5977afd9d?lk3s=343af0a2&x-expires=2113059600&x-signature=RZ%2FSESkbC8PsxMCU74aT4wpFf3Y%3D&from=876277922","[月亮]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/cfa03e7f7b534eb2a9bc16fec54ed23f?lk3s=343af0a2&x-expires=2113059600&x-signature=N%2Ftdx%2Fao74dSCUrK9Kbh%2FYcx9tI%3D&from=876277922","[给跪了]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/21d2a8bbe630496d88c03fa9179b17cb?lk3s=343af0a2&x-expires=2113059600&x-signature=vcA1Ovt2kauhoXNRvqGzdNCDlZk%3D&from=876277922","[蕉绿]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/ac2d04da5bf54c8bb12628510d8718ba?lk3s=343af0a2&x-expires=2113059600&x-signature=vKn0GWI0OUa3vl2ooUFGwbsE95c%3D&from=876277922","[扎心]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/e6121879b6de4bd08d35a312574f6563?lk3s=343af0a2&x-expires=2113059600&x-signature=Sb9%2Bsf%2F9jHrbK3kZXUwy1eleYrs%3D&from=876277922","[胡瓜]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/5f3bb76347cd49e4935300b507353f68?lk3s=343af0a2&x-expires=2113059600&x-signature=VZJOn87L3Kix0wdM1rWystm3TF8%3D&from=876277922","[打call]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/31a1efcf7c97414fae43d1d08058b0ee?lk3s=343af0a2&x-expires=2113059600&x-signature=vX8IKZO6ASKpVwqukbhXRQ9vhtc%3D&from=876277922","[栓Q]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/a948fa11ae344a1d91276235ab6bf70b?lk3s=343af0a2&x-expires=2113059600&x-signature=Wb%2BlX3KdJ91MJo77MKyp2L1JVuk%3D&from=876277922","[雪花]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/5144febc02ad42c082b83980d9159e13?lk3s=343af0a2&x-expires=2113059600&x-signature=Q9pST0JosMnYnlhayOQJIjKGBzw%3D&from=876277922","[圣诞树]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/9d3184f19a0042f2886922fd6d1b6823?lk3s=343af0a2&x-expires=2113059600&x-signature=NNz1%2ByAHgKWoc8Iq45ULDojmQ64%3D&from=876277922","[平安果]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/0855a7b63f1f437db4eaa3519d5dd4d5?lk3s=343af0a2&x-expires=2113059600&x-signature=hOVjOW%2BbxVBiza4xWSaphg7vZKI%3D&from=876277922","[圣诞帽]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/71d0ea5435d443519eafc2d72eee07c7?lk3s=343af0a2&x-expires=2113059600&x-signature=drH9712SHmttzuXboldKacmG7jg%3D&from=876277922","[气球]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/2eb779c7734345979bd3f866989a167f?lk3s=343af0a2&x-expires=2113059600&x-signature=bWw46pIVZxFXUhKXOhVKoiGV0RA%3D&from=876277922","[烟花]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/e679017985b54d19b23668fc3437a1a1?lk3s=343af0a2&x-expires=2113059600&x-signature=0%2FJL%2B86VXir6WnMwXsnvl%2BfpuSU%3D&from=876277922","[福]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/c5dd439d89754e4aa6c553a244aacc4b?lk3s=343af0a2&x-expires=2113059600&x-signature=lmavCHdiIP0DvwLMDZ7u56IBbyc%3D&from=876277922","[candy]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/cce110c8f9f74a898a21ab413fb6cc63?lk3s=343af0a2&x-expires=2113059600&x-signature=xAAdT1AkeRZ47n4kCI5lkejeIKk%3D&from=876277922","[糖葫芦]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/f99e62388e6c4553974f1fe44f602456?lk3s=343af0a2&x-expires=2113059600&x-signature=Szxe9UisR%2FCbWAZbJ4eiZRzt4CU%3D&from=876277922","[鞭炮]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/237a828fd0964b2b9510c15de33383ad?lk3s=343af0a2&x-expires=2113059600&x-signature=2n4PGah7V%2BykCVeL2sKdDbYewsI%3D&from=876277922","[元宝]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/6c0ebb50021a4b9e84cb5908be4eb5ef?lk3s=343af0a2&x-expires=2113059600&x-signature=jbRFB4L%2Fo1spGxW7JXtTx%2BPanDo%3D&from=876277922","[灯笼]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/a7a43e8805fc425990fed26d8be5b7b6?lk3s=343af0a2&x-expires=2113059600&x-signature=0k6f26TG7GFEeJcLTBlIqeEjBwQ%3D&from=876277922","[锦鲤]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/f88e3e8d639b438aaa084549086fbb46?lk3s=343af0a2&x-expires=2113059600&x-signature=cZ6eX0BMRdLd5zeby7k5U1clThQ%3D&from=876277922","[巧克力]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/c6db9180292c47779624a865d80f67e7?lk3s=343af0a2&x-expires=2113059600&x-signature=yz5jVo1GhN3iM4zZUpl1Zcx4zaU%3D&from=876277922","[戒指]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/f8eb6c5b5d6640cc82de8ecd4acd33d0?lk3s=343af0a2&x-expires=2113059600&x-signature=%2BmvyWkuPK8WOtv8yeTJPmPO1%2FhE%3D&from=876277922","[棒棒糖]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/38fd079e306a40e4953bdf4a5d8a16db?lk3s=343af0a2&x-expires=2113059600&x-signature=ZSHFoEWV7GXNSiq5erAPA8o0MuU%3D&from=876277922","[纸飞机]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/c0e6de9ee9d646d0a0d01831f3870787?lk3s=343af0a2&x-expires=2113059600&x-signature=hbSKJoD9v0z2q6A2ukOYfiDTbeo%3D&from=876277922","[粽子]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/ce5e59e1376d440b98bb738c90e1a6e1?lk3s=343af0a2&x-expires=2113059600&x-signature=FFaqzkVE%2FsXX9tKhurWZRyc7TZg%3D&from=876277922","[爱慕]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/27a1d35dea9748ac8c14f6c2c9829965?lk3s=343af0a2&x-expires=2113059600&x-signature=td9WhNWsouSVIpb6jlqBXwzF7KA%3D&from=876277922","[哭]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/2d8dc1e2bb8a417cab4130df2d10e478?lk3s=343af0a2&x-expires=2113059600&x-signature=a6l5cCTZHsaYHn%2FjJN1mM6Z0VQw%3D&from=876277922","[怒]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/156352b6879b4b5f96fd80434ff72c8e?lk3s=343af0a2&x-expires=2113059600&x-signature=toqIi1n0bIPfZw7DJcIaib%2FZ02Q%3D&from=876277922","[生气]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/156352b6879b4b5f96fd80434ff72c8e?lk3s=343af0a2&x-expires=2113059600&x-signature=toqIi1n0bIPfZw7DJcIaib%2FZ02Q%3D&from=876277922","[酷]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/0fac43466165409a805b3b6e3547ccef?lk3s=343af0a2&x-expires=2113059600&x-signature=676fPLO7wC%2B%2BGpu%2FqI9YbznDwdw%3D&from=876277922","[吃瓜]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/2e2059714acb489483735cbe63ff7dbc?lk3s=343af0a2&x-expires=2113059600&x-signature=tWnu0c9JteSflaJ2bPolczeY6pw%3D&from=876277922","[什么]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/9ea78ef420fa4bf1b7e544a01e75b830?lk3s=343af0a2&x-expires=2113059600&x-signature=btaZA1KEn6dw8t1CgMH3aL%2BYhcI%3D&from=876277922","[疑惑]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/9ea78ef420fa4bf1b7e544a01e75b830?lk3s=343af0a2&x-expires=2113059600&x-signature=btaZA1KEn6dw8t1CgMH3aL%2BYhcI%3D&from=876277922","[探究]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/3cf77301823a4e969cc4c0a04d245f3d?lk3s=343af0a2&x-expires=2113059600&x-signature=xwOSIiT6tG%2BM%2FdpmYpf0Uupa1FM%3D&from=876277922","[爽]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/9b931359a63a42f693fdabe5934e95a9?lk3s=343af0a2&x-expires=2113059600&x-signature=jMBcQ8qQdr50GhGcm9x28jke7HA%3D&from=876277922","[开心]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/9b931359a63a42f693fdabe5934e95a9?lk3s=343af0a2&x-expires=2113059600&x-signature=jMBcQ8qQdr50GhGcm9x28jke7HA%3D&from=876277922","[重拳出击]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/5bede8c4134b4be798c924faee784650?lk3s=343af0a2&x-expires=2113059600&x-signature=HXjGIgoupn6nA8N1ZYuXxiLdKns%3D&from=876277922","[求爆更]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/3b99deef770044d79182c18a854f4f27?lk3s=343af0a2&x-expires=2113059600&x-signature=Goxpb2n1L9ocd36HGajBrrkeImM%3D&from=876277922","[催更]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/3b99deef770044d79182c18a854f4f27?lk3s=343af0a2&x-expires=2113059600&x-signature=Goxpb2n1L9ocd36HGajBrrkeImM%3D&from=876277922","[没看够]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/007064f99b694041a1890e52ff8c5768?lk3s=343af0a2&x-expires=2113059600&x-signature=F0t%2Fm6b7nESwevYN16ZnQpfpQn8%3D&from=876277922","[赶稿中]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/fb3fb08ab5204f2a83086d782944882d?lk3s=343af0a2&x-expires=2113059600&x-signature=t3qh3w8SCmKtSagY3O18%2F3s6KQ0%3D&from=876277922","[笑]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/54a0f69dc150401a85ba8c20c1a05db1?lk3s=343af0a2&x-expires=2113059600&x-signature=3IDBhfn7ceSJvVvqDaR2opF9QHw%3D&from=876277922","[哈哈]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/ce993ad237174993a2ed8de550a63772?lk3s=343af0a2&x-expires=2113059600&x-signature=jrbi%2BLFvB1NIbNRt8nLbF5uappA%3D&from=876277922","[哈哈哈]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/ce993ad237174993a2ed8de550a63772?lk3s=343af0a2&x-expires=2113059600&x-signature=jrbi%2BLFvB1NIbNRt8nLbF5uappA%3D&from=876277922","[破涕为笑]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/e4f0c86449754bab8ae2cefe6317ceee?lk3s=343af0a2&x-expires=2113059600&x-signature=yhZSxNgEYsG%2FdQN6NfPK3xS3uA8%3D&from=876277922","[捂脸哭]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/e4f0c86449754bab8ae2cefe6317ceee?lk3s=343af0a2&x-expires=2113059600&x-signature=yhZSxNgEYsG%2FdQN6NfPK3xS3uA8%3D&from=876277922","[哭笑]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/e4f0c86449754bab8ae2cefe6317ceee?lk3s=343af0a2&x-expires=2113059600&x-signature=yhZSxNgEYsG%2FdQN6NfPK3xS3uA8%3D&from=876277922","[惊呆]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/7181d20e807f4c5787f484531d1d8468?lk3s=343af0a2&x-expires=2113059600&x-signature=4Rulqc2fM76YcbUZ9Sb8yOD7a30%3D&from=876277922","[吃惊]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/7181d20e807f4c5787f484531d1d8468?lk3s=343af0a2&x-expires=2113059600&x-signature=4Rulqc2fM76YcbUZ9Sb8yOD7a30%3D&from=876277922","[惊讶]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/7181d20e807f4c5787f484531d1d8468?lk3s=343af0a2&x-expires=2113059600&x-signature=4Rulqc2fM76YcbUZ9Sb8yOD7a30%3D&from=876277922","[无语]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/67f5a31e2895499dbfff97ff81efb0f8?lk3s=343af0a2&x-expires=2113059600&x-signature=OnTOj5xfYq2PcpKYO%2BFOthnv5vE%3D&from=876277922","[尴尬]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/160eca1320584e2e87122e7d7ba72a53?lk3s=343af0a2&x-expires=2113059600&x-signature=pZCjTaVCi1Bsw5BHEiQibngegjE%3D&from=876277922","[汗]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/0f7be11419c44d1ab158bbafa666101c?lk3s=343af0a2&x-expires=2113059600&x-signature=hlWgw5aKlg04bt36%2B0s%2FmvDd%2BuU%3D&from=876277922","[流汗]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/0f7be11419c44d1ab158bbafa666101c?lk3s=343af0a2&x-expires=2113059600&x-signature=hlWgw5aKlg04bt36%2B0s%2FmvDd%2BuU%3D&from=876277922","[悲伤]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/697dc91cd453495d988628058582fed3?lk3s=343af0a2&x-expires=2113059600&x-signature=%2FBkBRY%2BDcDCHOfaGFYdNzmrAAWU%3D&from=876277922","[抱抱]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/299f50b8f96640d5b349cc6cb4a76030?lk3s=343af0a2&x-expires=2113059600&x-signature=eoJXLLfsHFJh1FM8wj%2Fk4r6t%2BpU%3D&from=876277922","[祈祷]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/3f67722d0c694372b7023deda01bd91c?lk3s=343af0a2&x-expires=2113059600&x-signature=qWx3YLnnvSajdX7139ZBGRBi3yo%3D&from=876277922","[干杯]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/a0a1e35991334532b142572d93f38ac5?lk3s=343af0a2&x-expires=2113059600&x-signature=ZvNi7HNqZk9WlRWDhMOgvzJKwxQ%3D&from=876277922","[玫瑰花]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/683fcd46faf148af99c90e36ccc4c013?lk3s=343af0a2&x-expires=2113059600&x-signature=ixCVE7vfL0cSwYQjHXBZVaVztJw%3D&from=876277922","[牛]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/0b815bcdb647471b9281e3105d8d6c8e?lk3s=343af0a2&x-expires=2113059600&x-signature=rnmr8JNGtFgMjeuZAUaCLE5kpNY%3D&from=876277922","[狗头]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/2ddc8ae48fae4a4fb3767f666bb79d95?lk3s=343af0a2&x-expires=2113059600&x-signature=pOJZSiI6PlXiucsXO748qOcQiFM%3D&from=876277922","[加油]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/632214f7625a41ec8b558961929153f8?lk3s=343af0a2&x-expires=2113059600&x-signature=9cM3r69LvD7RFUtxHqRrf2PCPb4%3D&from=876277922","[菜]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/62baecf5a0084194ac383d3d199ab597?lk3s=343af0a2&x-expires=2113059600&x-signature=Cvz8c3KE0KvfapkJ%2Ftk7Phk7jOY%3D&from=876277922","[爱了]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/427b632213784532a4076c3b0ab269fb?lk3s=343af0a2&x-expires=2113059600&x-signature=PINKoP1y9pCeMeU8Jhf94m261e0%3D&from=876277922","[心动]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/427b632213784532a4076c3b0ab269fb?lk3s=343af0a2&x-expires=2113059600&x-signature=PINKoP1y9pCeMeU8Jhf94m261e0%3D&from=876277922","[吐舌头]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/e577535321324e68a0cc8fcff1a2f421?lk3s=343af0a2&x-expires=2113059600&x-signature=QrUx4fIYNmuMMidoaLNV3RGt7RU%3D&from=876277922","[嫌弃]":"https://p3-pc-sign.douyinpic.com/obj/tos-cn-i-tsj2vxp0zn/5c13cbb44f334122a9cd7cf4bcc6598e?lk3s=343af0a2&x-expires=2113059600&x-signature=QQUV19xhS4lwCfH18cSa6gWj43M%3D&from=876277922"};
var HG_READ_HOSTS = ['api5-normal-lq.fqnovel.com', 'api5-normal-lf.fqnovel.com', 'api5-normal-hl.fqnovel.com', 'api3-normal-lq.fqnovel.com'];
var HG_PLAY_HOSTS = HG_READ_HOSTS.slice(0, 2);
var HG_PLAY_QUERY = 'device_platform=android&os=android&ssmix=a&_rticket=1795523703447&cdid=8478aa3c-94a0-4d9b-88f1-e2c519b6b16c&channel=xiaomi_8662_64&aid=8662&app_name=novelread&version_code=74532&version_name=7.4.5.32&manifest_version_code=74532&update_version_code=74532&resolution=1080*2115&dpi=440&device_type=MI+8+SE&device_brand=Xiaomi&language=zh&os_api=29&os_version=10&ac=wifi&normal_session_cnt_in_day=2&is_64_runtime=true&is_64_device=true&&cold_start_session_cnt_in_day=1&host_abi=arm64-v8a&dragon_device_type=phone&sys_mini_window=0&pv_player=74532&app_mini_window=0&normal_session_id=8243edca-cc18-4742-8aaa-25a8efb477ee%231&is_x86_device=false&compliance_status=0&har_status=0&cold_start_session_id=fa9ab6b0-c8fd-46df-8e43-f5c990474fc5&cold_start_session_cnt_in_life=799&charging=1&normal_session_cnt_in_life=1474&is_power_save_mode=0&app_dark_mode=0&screen_brightness=12&battery_pct=100&down_speed=1048576&sys_dark_mode=0&need_personal_recommend=1&player_so_load=1&font_scale=100&is_android_pad_screen=0&network_type=4&rom_version=miui_V125_V12.5.1.0.QEBCNXM&current_volume=0&iid=1342983445415280&device_id=322574690818723&klink_egdi=AALa6LEV-0k227xFG2xujYEgG1vQBl-uwGZUor0zjUYF99bUWJ2iVAFf';
var HG_PATH_SEARCH = '/reading/bookapi/search/tab/v';
var HG_PATH_DETAIL_V2 = '/reading/bookapi/video_tab/video_detail/v1/';
var HG_PATH_DETAIL_V1 = '/novel/player/video_detail/v1/';
var HG_PATH_PLAY = '/reading/bookapi/video_tab/multi_video_model/v1/';
var HG_PATH_PLAY_SINGLE = '/reading/bookapi/video_tab/video_model/v1/';
var HG_PATH_PLAYER = '/novel/player/multi_video_model/player/v1';
var HG_PATH_PLAYER_MODEL = '/novel/player/multi_video_model/v1/';
var HG_PATH_LEGACY = '/novel/player/video_model/v1/';
var HG_READ_PLAY_HOSTS = ['reading.snssdk.com', 'api5-normal-sinfonlinea.fqnovel.com', 'api5-normal-sinfonlinec.fqnovel.com'];
var HG_V5_HOSTS = ['api5-normal-sinfonlinea.fqnovel.com', 'api5-normal-sinfonlinec.fqnovel.com', 'reading.snssdk.com'];
var HG_PLAY_LANES = [
    // player_v5 是 75132 的主路由，先走它：video_tab 的两个 GET 目前稳定回
    // HTTP 200 空包，放在前面只会多两跳并触发 lane 冷却。
    { id: 'player_v5', kind: 'post', sign: 'v5', path: HG_PATH_PLAYER, hosts: HG_V5_HOSTS },
    { id: 'player_v5_model', kind: 'post', sign: 'v5', path: HG_PATH_PLAYER_MODEL, hosts: HG_V5_HOSTS },
    { id: 'video_tab_multi', kind: 'get', path: HG_PATH_PLAY, hosts: HG_READ_PLAY_HOSTS },
    { id: 'video_tab_single', kind: 'get', path: HG_PATH_PLAY_SINGLE, hosts: HG_READ_PLAY_HOSTS },
    { id: 'player_legacy', kind: 'post', sign: 'legacy', path: HG_PATH_LEGACY, hosts: HG_V5_HOSTS }
];
var HG_LANE_MEM = { preferred: 0, empty: {}, penalty: {} };
var TT_MAGIC = [0x74, 0x63, 0x05, 0x10, 0x00, 0x00];
var TT_SALT = [
    0x4d, 0xd4, 0xc2, 0xe6, 0xb8, 0x31, 0x62, 0x09, 0x0e, 0x52, 0xb3, 0xc7, 0xa6, 0x73, 0x3b, 0xa4,
    0x1c, 0xb2, 0x46, 0x2b, 0x82, 0x9a, 0xb5, 0x8a, 0x19, 0x6b, 0x39, 0xdb, 0x57, 0x17, 0x75, 0x24,
    0xf4, 0x9b, 0xaf, 0x7f, 0x08, 0xe8, 0xd6, 0x8d, 0x26, 0xa7, 0x2e, 0x37, 0xc1, 0xa9, 0x5a, 0x2f,
    0x1f, 0x05, 0xa5, 0x18, 0x92, 0xae, 0xf2, 0x94, 0x97, 0x32, 0xb6, 0x2a, 0x38, 0xaa, 0xdd, 0x58
];
function rndByte() { return Math.floor(Math.random() * 256); }
function rnd32() { var i, r = 0; for (i = 0; i < 4; i++) r = ((r * 256) + rndByte()) >>> 0; return r; }
function hex2(b) { return (b < 16 ? '0' : '') + b.toString(16); }
function uuid4() {
    var b = [], i, s = '';
    for (i = 0; i < 16; i++) b.push(rndByte());
    b[6] = (b[6] & 15) | 64; b[8] = (b[8] & 63) | 128;
    for (i = 0; i < 16; i++) { s += hex2(b[i]); if (i === 3 || i === 5 || i === 7 || i === 9) s += '-'; }
    return s;
}
function newDevice() {
    return {
        DeviceID: '', InstallID: '', DeviceToken: '', KlinkEGDI: '', TTReq: '',
        CDID: uuid4(), OpenUDID: hex2(rndByte()) + hex2(rndByte()) + hex2(rndByte()) + hex2(rndByte()) + hex2(rndByte()) + hex2(rndByte()) + hex2(rndByte()) + hex2(rndByte()),
        ClientUDID: uuid4(), OAID: uuid4(), ReqID: uuid4(),
        Channel: 'xiaomi_8662_64', DeviceBrand: 'Xiaomi', DeviceModel: '23127PN0CC', DeviceType: '23127PN0CC',
        OSVersion: '14', OSAPI: '34', Resolution: '1200*2670', DisplayRes: '2670x1200', DPI: '460',
        Build: 'UKQ1.230804.001', StoreRegion: 'cn-zj', StoreRegionSrc: 'did'
    };
}
function hgUserAgent(d, code) {
    var model = d.DeviceType || d.DeviceModel || '23127PN0CC';
    var os = d.OSVersion || '14';
    var build = d.Build || 'UKQ1.230804.001';
    return 'com.phoenix.read/' + code + ' (Linux; U; Android ' + os + '; zh_CN; ' + model + '; Build/' + build + '; Cronet/TTNetVersion:8d40f833 QuicVersion:462f352c 2026-08-31)';
}
function hgAuthCookie(st) {
    if (!st || !isObj(st.auth)) return '';
    var c = txt(st.auth.cookie).replace(/[\r\n\x00-\x1f\x7f]/g, '');
    c = trim(c);
    return c.length > 8192 ? c.slice(0, 8192) : c;
}
function hgAuthToken(st) {
    if (!st || !isObj(st.auth)) return '';
    var t = trim(txt(st.auth.token));
    if (!t) {
        var cookie = hgAuthCookie(st), m = /(?:^|;\s*)(?:sessionid_ss|sessionid)=([^;]+)/i.exec(cookie);
        if (m) {
            t = trim(m[1]);
            try { t = trim(decodeURIComponent(t)); } catch (_) {}
        }
    }
    if (!t || t.length > 8192 || /[\s;\x00-\x1f\x7f]/.test(t)) return '';
    return t;
}
function hgCookie(d, authCookie) {
    var r = d.StoreRegion || 'cn-zj', s = d.StoreRegionSrc || 'did';
    var c = 'passport_csrf_token=; passport_csrf_token_default=; store-region=' + r + '; store-region-src=' + s + '; install_id=' + d.InstallID;
    if (d.TTReq) c += '; ttreq=' + d.TTReq;
    if (authCookie) c += '; ' + authCookie;
    return c;
}
function hgPlaybackCookie(d) {
    var r = d.StoreRegion || 'cn-zj', s = d.StoreRegionSrc || 'did';
    var c = 'store-region=' + r + '; store-region-src=' + s + '; install_id=' + d.InstallID;
    if (d.TTReq) c += '; ttreq=' + d.TTReq;
    return c;
}
function hgPlayQuery(d, vid, rt) {
    var parts = HG_PLAY_QUERY.split('&'), out = [], i, part, key, v;
    var ident = {
        iid: d.InstallID, device_id: d.DeviceID, cdid: d.CDID, channel: d.Channel,
        device_type: d.DeviceType, device_brand: d.DeviceBrand, os_api: d.OSAPI,
        os_version: d.OSVersion, resolution: d.Resolution, dpi: d.DPI, klink_egdi: d.KlinkEGDI
    };
    for (i = 0; i < parts.length; i++) {
        part = parts[i];
        if (!part) continue;
        key = part.split('=')[0];
        if (key === '_rticket') { out.push('_rticket=' + rt); continue; }
        if (key === 'version_code' || key === 'manifest_version_code' ||
            key === 'update_version_code' || key === 'pv_player') {
            out.push(key + '=' + HG_PLAY_VERSION);
            continue;
        }
        if (Object.prototype.hasOwnProperty.call(ident, key)) {
            v = String(ident[key] || '');
            if (v) out.push(key + '=' + v.replace(/ /g, '+'));
            continue;
        }
        out.push(part);
    }
    out.push('video_id=' + qescape(vid));
    out.push('video_platform=1024');
    out.push('need_all_video_definition=1');
    return out.join('&');
}
function hgBaseParams(d) {
    return {
        aid: '8662', app_name: 'novelread', device_platform: 'android', os: 'android', ssmix: 'a',
        language: 'zh', host_abi: 'arm64-v8a', dragon_device_type: 'phone', version_code: '73932',
        version_name: '7.3.9.32', manifest_version_code: '73932', update_version_code: '73932',
        channel: d.Channel, device_type: d.DeviceType, device_brand: d.DeviceBrand, os_api: d.OSAPI,
        os_version: d.OSVersion, resolution: d.Resolution, dpi: d.DPI, iid: d.InstallID, device_id: d.DeviceID
    };
}
function qescape(s) {
    var bytes = utf8(String(s)), out = '', i, b;
    for (i = 0; i < bytes.length; i++) {
        b = bytes[i];
        if (b === 32) out += '+';
        else if ((b >= 48 && b <= 57) || (b >= 65 && b <= 90) || (b >= 97 && b <= 122) || b === 45 || b === 46 || b === 95 || b === 126) out += String.fromCharCode(b);
        else out += '%' + (b < 16 ? '0' : '') + b.toString(16).toUpperCase();
    }
    return out;
}
function qencode(params) {
    var keys = [], k, out = [], i;
    for (k in params) if (Object.prototype.hasOwnProperty.call(params, k)) keys.push(k);
    keys.sort();
    for (i = 0; i < keys.length; i++) out.push(qescape(keys[i]) + '=' + qescape(params[keys[i]]));
    return out.join('&');
}
function registerPlaintext(d, nowMs) {
    var oaid = d.OAID || d.ReqID;
    return JSON.stringify({
        magic_tag: 'ss_app_log',
        header: {
            display_name: '红果免费短剧',
            update_version_code: 73932,
            manifest_version_code: 73932,
            app_version_minor: '7.3.9.32',
            aid: 8662,
            channel: d.Channel,
            package: 'com.phoenix.read',
            app_version: '7.3.9.32',
            version_code: 73932,
            os: 'Android',
            os_version: d.OSVersion,
            os_api: 34,
            device_model: d.DeviceType || d.DeviceModel,
            device_brand: d.DeviceBrand || 'Xiaomi',
            device_manufacturer: d.DeviceBrand || 'Xiaomi',
            cpu_abi: 'arm64-v8a',
            language: 'zh',
            timezone: 8,
            access: 'wifi',
            region: 'CN',
            tz_name: 'Asia/Shanghai',
            tz_offset: 28800,
            cdid: d.CDID,
            openudid: d.OpenUDID,
            clientudid: d.ClientUDID,
            ipv6_list: [],
            sim_serial_number: [],
            oaid: {
                req_id: oaid, hw_id_version_code: '0', take_ms: '6', is_track_limited: 'false',
                query_times: '1', id: oaid, time: String(nowMs - 200)
            },
            oaid_may_support: true,
            req_id: d.ReqID,
            device_platform: 'android',
            guest_mode: 0,
            is_system_app: 0,
            sdk_flavor: 'china',
            device_id: '0',
            install_id: '0'
        },
        _gen_time: nowMs
    });
}
function ttEncrypt(plain, key) {
    var gz = gzipStored(plain), inner = sha512(key), outer = sha512(inner.concat(TT_SALT));
    var k = outer.slice(0, 16), iv = outer.slice(16, 32);
    var payload = sha512(gz).concat(gz);
    var ct = aesCbcEncrypt(payload, k, iv);
    return TT_MAGIC.concat(key, ct);
}
function hgRegisterStep(state, d) {
    var now = (new Date()).getTime();
    var plain = utf8(registerPlaintext(d, now));
    var key = [], i;
    for (i = 0; i < 32; i++) key.push(rndByte());
    var body = ttEncrypt(plain, key);
    var stub = hex(md5(body)).toUpperCase();
    var url = 'https://' + HG_REG_HOST + HG_REG_PATH + '?req_id=' + qescape(d.ReqID) + '&tt_data=a';
    var headers = {
        'User-Agent': hgUserAgent(d, HG_VCODE),
        'Content-Type': 'application/octet-stream;tt-data=a',
        'log-encode-type': 'gzip',
        'sdk-version': '2',
        'passport-sdk-version': '5051452',
        'x-vc-bdturing-sdk-version': '4.0.3.cn',
        'x-ss-dp': '8662',
        'X-SS-STUB': stub
    };
    state.stage = 'register';
    return { type: 'http', request: { method: 'POST', url: url, headers: headers, body_base64: b64(body) }, state: state };
}
function hgParseRegister(body) {
    var top = JSON.parse(body), d = {};
    function pick(a, b) {
        var v = top[a];
        if (v === undefined || v === null || v === '') v = top[b];
        if (v === undefined || v === null) return '';
        return String(v);
    }
    d.DeviceID = pick('device_id_str', 'device_id');
    d.InstallID = pick('install_id_str', 'install_id');
    d.DeviceToken = top.device_token ? String(top.device_token) : '';
    d.KlinkEGDI = top.klink_egdi ? String(top.klink_egdi) : '';
    if (!d.DeviceID || d.DeviceID === '0' || !d.InstallID || d.InstallID === '0') throw new Error('device');
    return d;
}

/* ---------------------------------------------------------------- spade_a content key */
function popcount(x) { var n = 0; while (x) { n += x & 1; x >>>= 1; } return n; }
function spadeTransform(buf) {
    var out = [], esi = 0x55, ebx = 0xf6, i, b, edi;
    for (i = 0; i < buf.length; i++) {
        b = buf[i];
        if (i % 2 === 0) { edi = esi; esi = ebx; ebx = b; }
        else edi = b;
        esi ^= b;
        out[i] = (esi - popcount(i) - 0x15) & 255;
        esi = edi;
    }
    return out;
}
function spadeKey(s) {
    s = String(s).replace(/^\s+|\s+$/g, '');
    s = s.replace(/^"+|"+$/g, '');
    s = s.replace(/-/g, '+').replace(/_/g, '/');
    while (s.length % 4 !== 0) s += '=';
    var seed = b64dec(s), d, n, alt, out, raw;
    if (seed.length < 3) throw new Error('spade');
    d = seed[0] ^ seed[1] ^ seed[2];
    n = seed.length - 1;
    alt = seed.length - d + 0x2f;
    if (alt < n) n = alt;
    if (n < 33) throw new Error('spade');
    out = spadeTransform(seed.slice(1, 1 + n));
    var keyHex = '';
    for (var i = 1; i < 33; i++) keyHex += String.fromCharCode(out[i]);
    if (!/^[0-9a-fA-F]{32}$/.test(keyHex)) throw new Error('spade');
    return unhex(keyHex.toLowerCase());
}
/* ---------------------------------------------------------------- V2 plugin */
var SOURCE_ID = 'hongguo-v2';
var HG_PROFILE_LEGACY = 1588093228, HG_PROFILE_74332 = 646637794;
// Each episodes operation receives the complete video_list. Keep one snapshot
// within the catalogue limit, rather than reloading it every 100 rows.
var MAX_EPISODE_PAGE = 1000;

function isObj(v) { return v !== null && typeof v === 'object' && Object.prototype.toString.call(v) !== '[object Array]'; }
function isArr(v) { return Object.prototype.toString.call(v) === '[object Array]'; }
function txt(v) {
    if (typeof v === 'string') return v;
    if (typeof v === 'number' && isFinite(v)) return String(v);
    return '';
}
function num(v) {
    if (typeof v === 'number' && isFinite(v)) return Math.floor(v);
    if (typeof v === 'string') { var n = parseInt(v, 10); return isFinite(n) ? n : 0; }
    return 0;
}
function floatOf(v) {
    if (typeof v === 'number' && isFinite(v)) return v;
    if (typeof v === 'string') { var n = parseFloat(v); return isFinite(n) ? n : 0; }
    return 0;
}
function truthy(v) { return v === true || v === 1 || v === '1' || v === 'true' || v === 'True'; }
function trim(s) { return String(s).replace(/^\s+|\s+$/g, ''); }
function validText(s, max) {
    return typeof s === 'string' && s.length > 0 && s.length <= max && trim(s) !== '' &&
        !/[\x00-\x1f\x7f]/.test(s);
}
function validCursor(s, max) {
    return typeof s === 'string' && s.length <= max && !/[\x00-\x1f\x7f]/.test(s);
}
function fail(code, message) { return { type: 'error', code: code, message: message }; }
function ok(data) { return { type: 'result', data: data }; }
function nowSec() { return Math.floor((new Date()).getTime() / 1000); }

function httpStep(state, method, url, headers, body, bodyBase64) {
    var req = { method: method, url: url, headers: headers };
    if (bodyBase64) req.body_base64 = bodyBase64;
    else if (body !== undefined) req.body = body;
    return { type: 'http', request: req, state: state };
}

function signedStep(state, path, params, hosts, hostIdx, stage, profile, extraHeaders) {
    var d = state.d, query = qencode(params), ts = nowSec();
    var host = hosts[hostIdx % hosts.length], authToken = hgAuthToken(state);
    var headers = {
        'User-Agent': hgUserAgent(d, HG_VCODE),
        'Accept': 'application/json; charset=utf-8',
        'Accept-Encoding': 'gzip',
        'Cookie': hgCookie(d, hgAuthCookie(state)),
        'x-helios': helios(ts, rnd32(), profile || HG_PROFILE_LEGACY),
        'x-medusa': medusa(path + '?' + query, ts, d.DeviceID, null)
    };
    if (authToken) headers['x-tt-token'] = authToken;
    if (extraHeaders) {
        for (var eh in extraHeaders) {
            if (Object.prototype.hasOwnProperty.call(extraHeaders, eh)) headers[eh] = extraHeaders[eh];
        }
    }
    state.stage = stage;
    state.hostIdx = hostIdx;
    return { type: 'http', request: { method: 'GET', url: 'https://' + host + path + '?' + query, headers: headers }, state: state };
}

function parseEnvelope(body) {
    if (typeof body !== 'string' || body === '') return null;
    var safe = body, top;
    try {
        safe = body.replace(/("(?:series_id|series_id_str|item_id|book_id|book_id_str|related_novel_book_id|related_album_id|album_id|group_id|comment_id|reply_id|user_id|user_id_str|uid|req_id|biz_user_id|actor_id|actor_id_str|target_user_id|vid|video_id|cell_id|id)"\s*:\s*)(\d{16,})/g, '$1"$2"');
    } catch (_) { safe = body; }
    try { top = JSON.parse(safe); } catch (_) { return null; }
    return isObj(top) ? top : null;
}
function envCode(top) {
    var c = top.code;
    if (c === undefined) c = top.Code;
    if (c === undefined || c === null || c === '' || c === 0 || c === '0') return 0;
    return String(c);
}
function mapCode(code) {
    var n = parseInt(code, 10);
    if (n === 401 || n === 40100 || n === 403 || n === 40300) return fail('unauthorized', '请先登录');
    if (n === 101108 || n === 101123 || n === 4001 || n === 101009 || n === 263175 || n === 263176 || n === 111 || n === 112) return fail('access_denied', 'source refused anonymous access');
    if (n === 100 || n === 101143 || n === 101144) return fail('rate_limited', 'source is rate limited');
    if (n === 100103 || n === 4000 || n === 101142 || n === 110) return fail('bad_request', 'source rejected the request');
    if (n === 101104 || n === 101109 || n === 101121 || n === 101137 || n === 101145 || n === 101115 || n === 101001 ||
        (n >= 101000 && n < 101200)) return fail('not_found', 'item or episode not found');
    return fail('upstream', 'source request failed');
}

/* ---------------------------------------------------------------- mapping */
function httpsUrl(raw) {
    var s = txt(raw);
    if (/^http:\/\//i.test(s)) return 'https://' + s.slice(7);
    return s;
}
function jpegCover(raw) {
    if (!raw) return '';
    var q = raw.indexOf('?'), path = q >= 0 ? raw.slice(0, q) : raw;
    var picStart = path.indexOf('/novel-pic/');
    if (picStart < 0) return raw;
    var picPath = path.slice(picStart);
    var t = picPath.indexOf('~tplv');
    if (t >= 0) picPath = picPath.slice(0, t);
    var exts = ['.heic', '.heif', '.image', '.jpeg', '.jpg', '.webp', '.png'], i;
    for (i = 0; i < exts.length; i++) {
        if (picPath.length > exts[i].length && picPath.slice(picPath.length - exts[i].length).toLowerCase() === exts[i]) {
            picPath = picPath.slice(0, picPath.length - exts[i].length); break;
        }
    }
    var rel = picPath.indexOf('/novel-pic/') === 0 ? picPath.slice('/novel-pic/'.length) : '';
    if (!rel || rel === picPath) return raw;
    return 'https://p3-novel.byteimg.com' + picPath + '~tplv-shrink:640:0.image';
}
function videos(node) {
    var out = [], seen = {};
    function walk(n) {
        var k, keys, j;
        if (isArr(n)) { for (var x = 0; x < n.length; x++) walk(n[x]); return; }
        if (!isObj(n)) return;
        if (txt(n.series_id) && txt(n.vid) && !seen[txt(n.series_id)]) {
            seen[txt(n.series_id)] = true;
            out.push(n);
        }
        keys = [];
        for (k in n) if (Object.prototype.hasOwnProperty.call(n, k)) keys.push(k);
        keys.sort();
        for (j = 0; j < keys.length; j++) walk(n[keys[j]]);
    }
    walk(node);
    return out;
}
function searchVideos(node) {
    var out = [], seen = {};
    function add(item, id) {
        if (!id || id === '0' || seen[id]) return;
        seen[id] = 1;
        out.push(item);
    }
    function walk(n) {
        var k, keys, j, i, row, info, id, title;
        if (isArr(n)) {
            for (i = 0; i < n.length; i++) walk(n[i]);
            return;
        }
        if (!isObj(n)) return;
        if (num(n.content_type) === 1003 && isObj(n.album_info)) {
            info = n.album_info;
            id = txt(info.album_id_str) || txt(info.album_id);
            title = trim(txt(info.title));
            if (id && id !== '0' && title) {
                add({
                    series_id: id, title: title, cover: txt(info.cover),
                    video_desc: txt(info.intro), episode_cnt: num(info.episode_cnt),
                    content_type: 1003, series_status: info.series_status
                }, id);
            }
            return;
        }
        if (txt(n.series_id) && (txt(n.vid) || isObj(n.video_detail) ||
            (txt(n.title) && (num(n.content_type) > 0 || txt(n.series_id_str))))) {
            var vd = isObj(n.video_detail) ? n.video_detail : null;
            var sTitle = trim(txt(n.title) || txt(n.series_title) || txt(vd && vd.series_title));
            var sid = txt(n.series_id);
            if (sid && sid !== '0' && sTitle) {
                add({
                    series_id: sid, vid: txt(n.vid), title: sTitle,
                    cover: txt(n.cover) || txt(vd && (vd.series_cover || vd.cover)),
                    video_desc: txt(n.video_desc) || txt(vd && (vd.series_intro || vd.video_desc)),
                    episode_cnt: num(n.episode_cnt) || num(vd && vd.episode_cnt),
                    content_type: num(n.content_type) || num(vd && vd.content_type),
                    series_status: n.series_status !== undefined ? n.series_status : (vd && vd.series_status)
                }, sid);
                return;
            }
        }
        keys = [];
        for (k in n) if (Object.prototype.hasOwnProperty.call(n, k)) keys.push(k);
        keys.sort();
        for (j = 0; j < keys.length; j++) walk(n[keys[j]]);
    }
    walk(node);
    return out;
}
function toItem(video) {
    var seriesID = txt(video.series_id), ct = num(video.content_type);
    var ex = {};
    if (ct) ex.content_type = ct;
    var out = {
        source: SOURCE_ID, id: seriesID, item_id: seriesID, type: 'series',
        title: txt(video.title),
        cover: jpegCover(txt(video.cover)),
        description: txt(video.video_desc),
        episode_count: num(video.episode_cnt)
    };
    if (ct === 1003) {
        hgApplyStatus(ex, {
            episode_cnt: video.episode_cnt,
            series_status: video.series_status,
            episode_right_text: ''
        }, null);
        out.badges = ex.status_text ? [ex.status_text] : [];
        out.tags = [];
    }
    if (ex.content_type || ex.status_text || ex.finished !== undefined || ex.release_status) out.extra = ex;
    return out;
}
function toDetailItem(video, itemId) {
    var cover = txt(video.series_cover) || txt(video.cover) || txt(video.series_cover_url) ||
        txt(video.cover_url) || txt(video.thumb_url), list = isArr(video.video_list) ? video.video_list : [], i;
    if (!cover || /\.(heic|heif)(\?|$)/i.test(cover)) {
        for (i = 0; i < list.length; i++) {
            if (isObj(list[i])) {
                var epCover = txt(list[i].cover) || txt(list[i].episode_cover);
                if (epCover) { cover = epCover; break; }
            }
        }
    }
    var ex = hgDetailExtra(video);
    var statusText = txt(ex.status_text);
    return {
        source: SOURCE_ID, id: itemId, item_id: itemId, type: 'series',
        title: txt(video.series_title),
        cover: jpegCover(cover),
        description: txt(video.series_intro),
        episode_count: num(video.episode_cnt),
        badges: statusText ? [statusText] : [], tags: isArr(ex.tags) ? ex.tags : [], extra: ex
    };
}
function episodeRows(video) {
    var list = isArr(video.video_list) ? video.video_list : [], rows = [], i, row, vid, idx, secs;
    for (i = 0; i < list.length; i++) {
        row = list[i];
        if (!isObj(row)) continue;
        vid = txt(row.vid);
        if (!vid) continue;
        idx = num(row.vid_index);
        secs = num(row.duration);
        rows.push({
            pos: i,
            index: idx,
            ct: txt(row.content_type),
            item: {
                id: vid, episode_id: vid, index: idx, title: '第' + idx + '集',
                duration_sec: secs, duration_ms: secs * 1000,
                cover: jpegCover(txt(row.cover) || txt(row.episode_cover))
            }
        });
    }
    rows.sort(function (a, b) { return a.index - b.index || a.pos - b.pos; });
    return rows;
}
function episodePage(st, video) {
    var rows = episodeRows(video), offset = num(st.cursor), page = [], i;
    if (!isFinite(offset) || offset < 0) offset = 0;
    offset = Math.floor(offset);
    for (i = offset; i < rows.length && i < offset + MAX_EPISODE_PAGE; i++) {
        if (rows[i] && rows[i].item) page.push(rows[i].item);
    }
    var next = offset + MAX_EPISODE_PAGE < rows.length ? String(offset + MAX_EPISODE_PAGE) : '';
    var data = { item_id: st.itemId, items: page, has_more: next !== '' };
    if (next) data.next_cursor = next;
    return ok(data);
}
function isAlbumVideo(video) {
    return isObj(video) && num(video.content_type) === 1003 &&
        !(isArr(video.video_list) && video.video_list.length > 0);
}
function albumDetailIssue(st, hostIdx) {
    var params = hgDevicePairs(st.d);
    var body = {
        album_id: st.itemId,
        biz_param: { video_platform: 3 },
        need_video_detail_info: true,
        series_ids: []
    };
    return hgApiStep(st, 'x_album_detail', 'POST', HG_PATH_ALBUM, params, body, HG_API_HOSTS, hostIdx);
}
function albumEpisodeTitle(album, video) {
    video = trim(txt(video));
    album = trim(txt(album));
    if (album && video.indexOf(album) === 0) {
        var rest = trim(video.slice(album.length));
        if (rest) return rest;
    }
    return video;
}
function albumDetailParse(top, albumId) {
    var data = isObj(top) && isObj(top.data) ? top.data : {};
    var raw = data.album_data;
    if (typeof raw === 'string') { try { raw = JSON.parse(raw); } catch (_) { raw = null; } }
    if (!isObj(raw)) return null;
    var title = trim(txt(raw.title)), list = isArr(raw.video_detail_list) ? raw.video_detail_list : [];
    var eps = [], i, row, vl, first, id, idx, secs, ct, et;
    for (i = 0; i < list.length; i++) {
        row = list[i];
        if (!isObj(row)) continue;
        id = txt(row.series_id_str) || txt(row.series_id);
        if (!id || id === '0') continue;
        vl = isArr(row.video_list) ? row.video_list : [];
        first = isObj(vl[0]) ? vl[0] : {};
        idx = num(first.vid_index) || (eps.length + 1);
        et = albumEpisodeTitle(title, txt(row.series_title) || txt(row.title) || ('第' + idx + '集'));
        secs = num(row.duration);
        ct = num(row.content_type) || 1001;
        eps.push({
            pos: i, id: id, index: idx, title: et, duration_sec: secs,
            cover: jpegCover(txt(row.series_cover) || txt(row.cover)),
            content_type: ct, vertical: truthy(first.vertical)
        });
    }
    eps.sort(function (a, b) { return a.index - b.index || a.pos - b.pos; });
    return {
        id: albumId, title: title,
        count: Math.max(num(raw.episode_cnt), eps.length),
        status: raw.series_status === undefined || raw.series_status === null ? undefined : num(raw.series_status),
        episodes: eps
    };
}
function albumEpisodeItem(row) {
    var item = {
        id: row.id, episode_id: row.id, index: row.index, title: row.title,
        duration_sec: row.duration_sec, duration_ms: row.duration_sec * 1000,
        cover: row.cover, content_type: row.content_type
    };
    item.extra = { content_type: row.content_type, vertical: row.vertical };
    return item;
}
function albumEpisodePage(st, album) {
    var rows = album.episodes, offset = num(st.cursor), page = [], i;
    if (!isFinite(offset) || offset < 0) offset = 0;
    offset = Math.floor(offset);
    for (i = offset; i < rows.length && i < offset + MAX_EPISODE_PAGE; i++) {
        page.push(albumEpisodeItem(rows[i]));
    }
    var next = offset + MAX_EPISODE_PAGE < rows.length ? String(offset + MAX_EPISODE_PAGE) : '';
    var data = { item_id: st.itemId, items: page, has_more: next !== '' };
    if (next) data.next_cursor = next;
    return data;
}
function settleAlbumDetail(item, album) {
    if (!album || album.count <= 0) return item;
    item.episode_count = album.count;
    if (!txt(item.title) && album.title) item.title = album.title;
    var ex = isObj(item.extra) ? item.extra : (item.extra = {});
    delete ex.upcoming;
    delete ex.status_text;
    delete ex.release_status;
    if (album.status !== undefined) ex.series_status = album.status;
    hgApplyStatus(ex, {
        episode_cnt: album.count,
        series_status: album.status,
        episode_right_text: ''
    }, null);
    item.badges = ex.status_text ? [ex.status_text] : [];
    return item;
}
function onAlbumDetail(st, res) {
    var hostIdx = st.hostIdx || 0, top = null, envelopeOk = false, businessError = false;
    if (res.status === 200 || res.status === 0) {
        top = parseEnvelope(res.body);
        if (top) {
            var code = envCode(top);
            if (code === 0) envelopeOk = true;
            else if (code === '110001') {
                top = null;
                if (hostIdx + 1 < HG_API_HOSTS.length) return albumDetailIssue(st, hostIdx + 1);
            } else {
                top = null;
                businessError = true;
            }
        }
    } else if (hostIdx + 1 < HG_API_HOSTS.length) {
        return albumDetailIssue(st, hostIdx + 1);
    }
    if (!top && !businessError && (res.status === 200 || res.status === 0) && hostIdx + 1 < HG_API_HOSTS.length) {
        return albumDetailIssue(st, hostIdx + 1);
    }
    var album = top ? albumDetailParse(top, st.itemId) : null;
    if (st.albumMode === 'detail') {
        var item = st.baseDetail;
        st.baseDetail = null;
        if (item && album) settleAlbumDetail(item, album);
        return item ? ok(item) : fail('upstream', 'detail state lost');
    }
    if (st.albumMode === 'episodes') {
        if (album) return ok(albumEpisodePage(st, album));
        return ok({ item_id: st.itemId, items: [], has_more: false });
    }
    if (st.albumMode === 'play') {
        if (album) {
            var i, row, nextEp = '';
            for (i = 0; i < album.episodes.length; i++) {
                if (album.episodes[i].id === st.episodeId) {
                    row = album.episodes[i];
                    if (i + 1 < album.episodes.length) nextEp = album.episodes[i + 1].id;
                    break;
                }
            }
            if (row) {
                st.ct = String(row.content_type || 1001);
                st.durationMs = row.duration_sec * 1000;
                st.nextEp = nextEp;
                return issuePlay(st, st.ct, 0);
            }
        }
        st.ct = st.playFallbackCt || '1004';
        return issuePlay(st, st.ct, 0);
    }
    return fail('upstream', 'unexpected album state');
}

/* ---------------------------------------------------------------- search */
function hgSearchFilter(raw) {
    var s = trim(txt(raw));
    if (!s || s === 'all' || s === '全部') return '';
    if (s === 'short_play' || s === '真人剧') return 'content_type_short_play';
    if (s === 'comic' || s === '漫剧') return 'content_type_dynamic_comic';
    if (s === 'ai_comic' || s === 'AI剧' || s === 'ai剧') return 'content_type_ai_dynamic_comic';
    if (s === 'film' || s === '影视剧') return 'content_type_long_video';
    if (s === 'content_type_short_play' || s === 'content_type_dynamic_comic' ||
        s === 'content_type_ai_dynamic_comic' || s === 'content_type_long_video') return s;
    return null;
}
function searchParams(st) {
    var p = hgBaseParams(st.d), count;
    p._rticket = String((new Date()).getTime());
    p.query = st.q;
    p.count = String(st.limit);
    p.offset = String(st.offset);
    p.tab_type = '11';
    p.use_correct = 'true';
    p.bookshelf_search_plan = '4';
    p.search_source = '1';
    p.tab_name = 'feed';
    p.bookstore_tab = '16';
    p.user_is_login = '0';
    if (st.filter) p.selected_items = st.filter;
    if (st.sid) p.search_id = st.sid;
    if (st.pb) p.passback = st.pb;
    return p;
}
function issueSearch(st, hostIdx) {
    return signedStep(st, HG_PATH_SEARCH, searchParams(st), HG_READ_HOSTS, hostIdx, 'search', HG_PROFILE_LEGACY);
}
function onSearch(st, res) {
    if (res.status !== 200 && res.status !== 0) {
        if (st.hostIdx + 1 < HG_READ_HOSTS.length) return issueSearch(st, st.hostIdx + 1);
        return fail('upstream', 'source search failed');
    }
    var top = parseEnvelope(res.body);
    if (!top) {
        if (st.hostIdx + 1 < HG_READ_HOSTS.length) return issueSearch(st, st.hostIdx + 1);
        return fail('upstream', 'source search failed');
    }
    var code = envCode(top);
    if (code !== 0) {
        if (code === '110001' && st.hostIdx + 1 < HG_READ_HOSTS.length) return issueSearch(st, st.hostIdx + 1);
        return mapCode(code);
    }
    var tabs = isArr(top.search_tabs) ? top.search_tabs : [], tab = null, i, found;
    for (i = 0; i < tabs.length; i++) {
        if (isObj(tabs[i]) && tab === null) tab = tabs[i];
        if (isObj(tabs[i]) && num(tabs[i].tab_type) === 11) { tab = tabs[i]; break; }
    }
    if (!tab) return ok({ items: st.items, has_more: false });
    found = searchVideos(tab.data);
    for (i = 0; i < found.length; i++) {
        var item = toItem(found[i]);
        if (!item.id || st.seen[item.id]) continue;
        st.seen[item.id] = true; st.items.push(item);
    }
    var next = '', adv = st.offset, sid, pb;
    if (truthy(tab.has_more)) {
        adv = num(tab.next_offset);
        if (adv <= st.offset) adv = found.length ? st.offset + found.length : st.offset;
        sid = txt(tab.search_id) || st.sid;
        pb = txt(tab.passback) || st.pb;
        if (adv > st.offset) next = adv + '|' + sid + '|' + pb;
    }
    if (st.offset === 0 && st.items.length < st.limit && next && st.pages < 3) {
        st.pages++; st.offset = adv; st.sid = sid; st.pb = pb;
        return issueSearch(st, 0);
    }
    var limited = st.items.slice(0, st.limit);
    if (st.items.length > st.limit) {
        // Upstream ignored count or returned extra rows: keep the cursor at the
        // number of rows actually returned so pagination does not skip items.
        next = (st.offset + limited.length) + '|' + (sid || st.sid) + '|' + (pb || st.pb);
    }
    var data = { items: limited, has_more: !!next };
    if (next) data.next_cursor = next;
    return ok(data);
}

/* ---------------------------------------------------------------- detail / episodes */
function issueDetail(st, legacy, hostIdx) {
    var p = hgBaseParams(st.d), path, stage;
    p._rticket = String((new Date()).getTime());
    if (legacy) { path = HG_PATH_DETAIL_V1; p.series_id = st.itemId; }
    else { path = HG_PATH_DETAIL_V2; p.video_series_id = st.itemId; p.vs_id_type = '1'; }
    stage = st.op === 'play' ? 'play_detail' : st.op;
    st.legacy = legacy;
    return signedStep(st, path, p, HG_READ_HOSTS, hostIdx, stage, HG_PROFILE_LEGACY);
}
function issueDetailPost(st, hostIdx) {
    var params = hgDevicePairs(st.d);
    return hgApiStep(st, 'x_detail_direct', 'POST', HG_PATH_SERIES, params, {
        biz_param: {
            caller_scene: 'single_col', detail_page_version: 0, from_video_id: '',
            need_all_video_definition: false, need_mp4_align: false, source: 4, video_id_type: 1
        },
        series_id: st.itemId
    }, HG_API_HOSTS, hostIdx);
}
function onDetailDirect(st, res) {
    var retry = function () {
        if ((st.hostIdx || 0) + 1 < HG_API_HOSTS.length) return issueDetailPost(st, (st.hostIdx || 0) + 1);
        st.legacy = false;
        return issueDetail(st, false, 0);
    };
    if (res.status !== 200 && res.status !== 0) return retry();
    var top = parseEnvelope(res.body);
    if (!top) return retry();
    var code = envCode(top);
    if (code !== 0) {
        if (code === '110001' || code === '100') return retry();
        return mapCode(code);
    }
    var data = isObj(top.data) ? top.data : {}, video = isObj(data.video_data) ? data.video_data : null;
    if (!video) return retry();
    var item = toDetailItem(video, st.itemId);
    return ok(hgMergeDetailExtra(item, video, data));
}
function nextDetail(st) {
    if (!st.legacy) return issueDetail(st, true, 0);
    if (st.op === 'play') return issuePlay(st, 1004, 0);
    return fail('not_found', 'item not found');
}
function nextDetailHost(st) {
    if ((st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) {
        return issueDetail(st, !!st.legacy, (st.hostIdx || 0) + 1);
    }
    return nextDetail(st);
}
function onDetail(st, res) {
    if (res.status === 404) return nextDetail(st);
    if (res.status !== 200 && res.status !== 0) return nextDetailHost(st);
    var top = parseEnvelope(res.body);
    if (!top) return nextDetailHost(st);
    var code = envCode(top);
    if (code !== 0) {
        if (code === '110001') return nextDetailHost(st);
        return nextDetail(st);
    }
    var data = isObj(top.data) ? top.data : {}, video = isObj(data.video_data) ? data.video_data : null;
    if (!video) return nextDetailHost(st);
    if (st.op === 'detail') {
        var item = toDetailItem(video, st.itemId);
        st.baseDetail = item;
        if (isAlbumVideo(video)) {
            st.albumMode = 'detail';
            return albumDetailIssue(st, 0);
        }
        return hgApiStep(st, 'x_detail_post', 'POST', HG_PATH_SERIES, hgDevicePairs(st.d), {
            biz_param: {
                caller_scene: 'single_col', detail_page_version: 0, from_video_id: '',
                need_all_video_definition: false, need_mp4_align: false, source: 4, video_id_type: 1
            },
            series_id: st.itemId
        }, HG_API_HOSTS, 0);
    }
    if (st.op === 'episodes') {
        if (isAlbumVideo(video)) {
            st.albumMode = 'episodes';
            return albumDetailIssue(st, 0);
        }
        if (episodeRows(video).length === 0) {
            st.episodesProbe = true;
            return hgApiStep(st, 'x_episodes_detail_post', 'POST', HG_PATH_SERIES, hgDevicePairs(st.d), {
                biz_param: {
                    caller_scene: 'single_col', detail_page_version: 0, from_video_id: '',
                    need_all_video_definition: false, need_mp4_align: false, source: 4, video_id_type: 1
                },
                series_id: st.itemId
            }, HG_API_HOSTS, 0);
        }
        return episodePage(st, video);
    }
    return playFromDetail(st, video);
}
function playFromDetail(st, video) {
    var rows = episodeRows(video), ct = txt(video.content_type) || '1004', i, row = null;
    st.nextEp = ''; st.durationMs = 0;
    if (isAlbumVideo(video) || rows.length === 0) {
        st.albumMode = 'play';
        st.playFallbackCt = txt(video.content_type) || '1004';
        return albumDetailIssue(st, 0);
    }
    for (i = 0; i < rows.length; i++) {
        if (rows[i].item.episode_id === st.episodeId) {
            row = rows[i];
            ct = rows[i].ct || ct;
            st.durationMs = rows[i].item.duration_ms;
            if (i + 1 < rows.length) st.nextEp = rows[i + 1].item.episode_id;
            break;
        }
    }
    st.ct = ct;
    return issuePlay(st, ct, 0);
}

/* ---------------------------------------------------------------- play */
/* ---------------------------------------------------------------- Gorgon V5 (player_v5 fallback) */
function bitrev8(v) { var r = 0, i; for (i = 0; i < 8; i++) r = ((r << 1) | ((v >> i) & 1)) & 255; return r; }
function rc4Gorgon(data, key) {
    var s = [], i, j = 0, out = [], x, y;
    for (i = 0; i < 256; i++) s[i] = i;
    for (i = 0; i < 256; i++) { j = (j + s[i] + key[i % key.length]) & 255; s[i] = s[j]; }
    i = 0; j = 0;
    for (var k = 0; k < data.length; k++) {
        i = (i + 1) & 255; x = s[i]; j = (j + x) & 255; y = s[j]; s[i] = y;
        out[k] = data[k] ^ s[(y + y) & 255];
    }
    return out;
}
function be32(v) { v >>>= 0; return [(v >>> 24) & 255, (v >>> 16) & 255, (v >>> 8) & 255, v & 255]; }
function gorgonAssemble(query, body, ts, random, frame, sdk) {
    var q = md5(utf8(query)), b = body && body.length ? md5(body) : [0, 0, 0, 0],
        data = q.slice(0, 4).concat(b.slice(0, 4), [0, 0, 0, 0], le32(sdk), be32(ts)),
        key = [0x4a, frame[0], 0x16, (random >>> 8) & 255, 0x47, 0x6c, frame[1], random & 255],
        o = rc4Gorgon(data, key), n = o.length, i, swapped, next;
    for (i = 0; i < n; i++) {
        swapped = ((o[i] >> 4) | (o[i] << 4)) & 255;
        next = i + 1 < n ? o[i + 1] : o[0];
        o[i] = (~(bitrev8(next ^ swapped) ^ 20)) & 255;
    }
    return hex([0x84, 0x04, random & 255, (random >>> 8) & 255, frame[0], frame[1]].concat(o));
}
function gorgonV5(query, ts, body) {
    return gorgonAssemble(query, body, ts, rnd32() & 0xffff, [0, 0], 0x040a0300);
}
function laneHosts(lane) { return lane.hosts; }
function laneNow() { return (new Date()).getTime(); }
function laneOrder() {
    var order = [], i, preferred = HG_LANE_MEM.preferred, now = laneNow();
    if (preferred >= 0 && preferred < HG_PLAY_LANES.length && (HG_LANE_MEM.penalty[preferred] || 0) <= now) order.push(preferred);
    for (i = 0; i < HG_PLAY_LANES.length; i++) {
        if (i !== preferred && (HG_LANE_MEM.penalty[i] || 0) <= now) order.push(i);
    }
    for (i = 0; i < HG_PLAY_LANES.length; i++) {
        if ((HG_LANE_MEM.penalty[i] || 0) > now) order.push(i);
    }
    return order;
}
function markLaneEmpty(lane) {
    var n = (HG_LANE_MEM.empty[lane] || 0) + 1;
    HG_LANE_MEM.empty[lane] = n;
    if (n >= 2) HG_LANE_MEM.penalty[lane] = laneNow() + 45000;
}
function markLaneSuccess(lane) {
    HG_LANE_MEM.preferred = lane;
    HG_LANE_MEM.empty[lane] = 0;
    delete HG_LANE_MEM.penalty[lane];
}
function playStep(st, laneIndex, hostIdx) {
    var d = st.d, rt = (new Date()).getTime(), ts = nowSec();
    var lane = HG_PLAY_LANES[laneIndex], host = laneHosts(lane)[hostIdx % laneHosts(lane).length];
    var query, pathQuery, headers, request, osPlayer = !!st.osPlayer;
    if (lane.kind === 'post') {
        var ct = num(st.ct) || 1004, signed, payload, body, pairs;
        if (lane.sign === 'legacy') {
            var legacyBiz = { need_all_video_definition: true, video_id_type: ct === 1001 ? 1 : 0, video_platform: 3 };
            if (osPlayer) { legacyBiz.device_level = 0; legacyBiz.use_os_player = true; }
            payload = JSON.stringify({ biz_param: legacyBiz, video_id: st.episodeId });
            body = utf8(payload);
            pairs = v5LegacyPairs(d, rt);
            if (osPlayer) pairs.player_so_load = '0';
            signed = v5SignLegacy(pairs, body, rt, d);
            if (!signed) return fail('upstream', 'playback signature unavailable');
            query = signed.query;
            pathQuery = lane.path + '?' + query;
            headers = {
                'User-Agent': hgUserAgent(d, 73932),
                'Accept': 'application/json; charset=utf-8,application/x-protobuf',
                'Content-Type': 'application/json; charset=utf-8',
                'Cookie': hgPlaybackCookie(d),
                'x-ss-stub': hex(md5(body)).toUpperCase(),
                'x-gorgon': gorgonV5(query, signed.ts, body),
                'x-khronos': signed.khronos,
                'x-helios': signed.helios,
                'x-medusa': signed.medusa,
                'x-argus': signed.argus,
                'x-ladon': signed.ladon
            };
            request = { method: 'POST', url: 'https://' + host + pathQuery, headers: headers, body: payload };
        } else {
            var map = {};
            map[String(ct)] = [st.episodeId];
            payload = JSON.stringify({
                biz_param: {
                    detail_page_version: 0, device_level: osPlayer ? 0 : 1, disable_digg_stat: false,
                    disable_video_relate_book: false, need_all_video_definition: true,
                    need_mp4_align: false, use_os_player: osPlayer, use_server_dns: false,
                    // 75132 的 Kotlin 模型里没有 videoPlatform 字段，但服务端
                    // 仍要求它：缺省会回 100001 "video platform ..."。
                    video_platform: 1024
                },
                mixed_video_id_map: map,
                dr_scene: 'player'
            });
            body = gzipStored(utf8(payload));
            pairs = v5PlayerPairs(d, rt);
            signed = v5SignPlayer(pairs, body, rt, d);
            if (!signed) return fail('upstream', 'playback signature unavailable');
            query = signed.query;
            pathQuery = lane.path + '?' + query;
            headers = {
                'User-Agent': hgUserAgent(d, 75132),
                'Accept': 'application/json; charset=utf-8,application/x-protobuf',
                'Accept-Encoding': 'gzip',
                'Content-Type': 'application/json; charset=utf-8',
                'Content-Encoding': 'gzip',
                'Cookie': hgPlaybackCookie(d),
                'x-ss-stub': hex(md5(body)).toUpperCase(),
                'x-gorgon': gorgonV5(query, signed.ts, body),
                'x-khronos': signed.khronos,
                'x-helios': signed.helios,
                'x-medusa': signed.medusa
            };
            request = { method: 'POST', url: 'https://' + host + pathQuery, headers: headers, body_base64: b64(body) };
        }
    } else {
        query = hgPlayQuery(d, st.episodeId, rt);
        if (osPlayer) query += '&device_level=0&use_os_player=1' + (String(st.ct) === '1001' ? '&video_id_type=1' : '');
        else if (String(st.ct) === '1001') query += '&video_id_type=1';
        pathQuery = lane.path + '?' + query;
        headers = {
            'User-Agent': hgUserAgent(d, 75132),
            'Accept': 'application/json; charset=utf-8,application/x-protobuf',
            'Accept-Encoding': 'gzip',
            'Cookie': hgPlaybackCookie(d),
            'x-helios': helios(ts, rnd32(), HG_PROFILE_74332),
            'x-medusa': medusa(pathQuery, ts, d.DeviceID, null)
        };
        request = { method: 'GET', url: 'https://' + host + pathQuery, headers: headers };
    }
    st.stage = 'play';
    st.lane = laneIndex;
    st.hostIdx = hostIdx;
    return { type: 'http', request: request, state: st };
}
function issuePlay(st, ct, hostIdx) {
    if (st.origCt === undefined) st.origCt = ct;
    st.ct = ct;
    if (!st.laneOrder) {
        st.laneOrder = laneOrder();
        st.lanePos = 0;
        st.hostIdx = 0;
    }
    if (typeof hostIdx === 'number') st.hostIdx = hostIdx;
    return playStep(st, st.laneOrder[st.lanePos], st.hostIdx);
}
function finishUndecodable(st) {
    if (st.undecodablePlan && !st.undecodableOsTried) {
        st.undecodableOsTried = true;
        st.osPlayer = true;
        st.laneOrder = [st.undecodableLane || st.lane || 0];
        st.lanePos = 0;
        st.hostIdx = 0;
        return playStep(st, st.laneOrder[0], 0);
    }
    if (st.undecodablePlan && !st.undecodableFbTried) {
        st.undecodableFbTried = true;
        var fb = fallbackAPIURL(st.undecodableModel);
        if (fb) {
            st.fbModel = st.undecodableModel;
            st.fbUndecodable = st.undecodablePlan;
            st.fbTried = true;
            st.stage = 'play_fallback';
            return { type: 'http', request: { method: 'GET', url: fb, headers: { 'Accept': 'application/json' } }, state: st };
        }
    }
    if (st.undecodablePlan) return ok(st.undecodablePlan);
    return null;
}
function nextPlayAttempt(st) {
    if (st.lanePos + 1 < st.laneOrder.length) {
        st.lanePos++;
        st.hostIdx = 0;
        return playStep(st, st.laneOrder[st.lanePos], 0);
    }
    var und = finishUndecodable(st);
    if (und) return und;
    if (!st.pugcTried && String(st.origCt || st.ct) !== '1001') {
        // 1004 / comic passes may not find a PUGC episode: retry the whole
        // lane set under content type 1001 with legacy video_id_type=1.
        st.pugcTried = true;
        st.ct = '1001';
        st.osPlayer = false;
        st.laneOrder = laneOrder();
        st.lanePos = 0;
        st.hostIdx = 0;
        return playStep(st, st.laneOrder[0], 0);
    }
    return rotateDevice(st);
}
function emptyPlayAttempt(st, cool) {
    if (cool !== false) markLaneEmpty(st.lane);
    return nextPlayAttempt(st) || fail('not_found', 'episode not found or unavailable');
}
function rotateDevice(st) {
    if (st.rot >= 2) return null;
    st.rot++;
    st.d = newDevice();
    st.laneOrder = null;
    st.lanePos = 0;
    st.hostIdx = 0;
    st.osPlayer = false;
    st.stage = 'register';
    return hgRegisterStep(st, st.d);
}
var HG_PLAY_UNAVAILABLE = {
    '101000': 1, '101001': 1, '101104': 1, '101109': 1,
    '101115': 1, '101121': 1, '101137': 1, '101145': 1
};
function onPlay(st, res) {
    if (res.status !== 200 && res.status !== 0) {
        return nextPlayAttempt(st) || fail('upstream', 'source playback failed');
    }
    var top = parseEnvelope(res.body);
    if (!top) return emptyPlayAttempt(st);
    var code = envCode(top);
    if (code !== 0) {
        // 110001 is the reading fleet's "envelope built, no model" catch-all,
        // not a content decision: try the next lane/device without cooling.
        // Content-unavailable codes can mean the episode lives under PUGC 1001;
        // retrying the lane/PUGC pass is handled by emptyPlayAttempt.
        if (code === '110001' || HG_PLAY_UNAVAILABLE[String(code)]) return emptyPlayAttempt(st, false);
        return mapCode(code);
    }
    var data = isObj(top.data) ? top.data : {}, model = null, v, vmd;
    v = data.video_model;
    if (typeof v === 'string') { try { model = JSON.parse(v); } catch (_) { model = null; } }
    else if (isObj(v)) model = v;
    if (!model) {
        var ctKey = String(num(st.ct) || 1004);
        vmd = isObj(data.video_model_data) ? data.video_model_data : data;
        if (isObj(vmd[ctKey])) vmd = vmd[ctKey];
        v = isObj(vmd.video_model) ? vmd : vmd[st.episodeId];
        if (!isObj(v)) v = data[st.episodeId];
        if (isObj(v)) {
            model = v.video_model;
            if (typeof model === 'string') { try { model = JSON.parse(model); } catch (_) { model = null; } }
        }
    }
    if (!isObj(model)) return emptyPlayAttempt(st);
    var plan = planFromModel(st, model);
    if (plan.type === 'error') {
        if (plan.code === 'unsupported') return emptyPlayAttempt(st, false);
        return plan;
    }
    if (plan.type !== 'result') return plan;
    if (!st.args.preview && plan.data && isArr(plan.data.streams)) {
        var decodable = false;
        for (var si = 0; si < plan.data.streams.length; si++) {
            if (plan.data.streams[si].codec !== 'bytevc2') { decodable = true; break; }
        }
        if (!decodable) {
            st.undecodablePlan = plan.data;
            st.undecodableLane = st.lane;
            st.undecodableModel = model;
            return nextPlayAttempt(st) || ok(st.undecodablePlan);
        }
    }
    markLaneSuccess(st.lane);
    return plan;
}
function shortSide(w, h) { return w <= 0 || h <= 0 ? 0 : (w < h ? w : h); }
function definitionNumber(s) {
    s = String(s).toLowerCase().replace(/^\s+|\s+$/g, '');
    if (s === '4k' || s === 'uhd') return 2160;
    if (s === '2k') return 1440;
    if (s === '8k') return 4320;
    if (s.length > 1 && (s.charAt(s.length - 1) === 'p' || s.charAt(s.length - 1) === 'k')) s = s.slice(0, -1);
    var n = parseInt(s, 10);
    return isFinite(n) && n > 0 ? n : 0;
}
function videoEntries(v) {
    var keys = [], out = [], i, entry;
    if (isArr(v)) return v;
    if (!isObj(v)) return out;
    for (i in v) if (Object.prototype.hasOwnProperty.call(v, i)) keys.push(i);
    keys.sort();
    for (i = 0; i < keys.length; i++) {
        entry = v[keys[i]];
        var mapKey = trim(txt(keys[i]));
        var defLike = definitionNumber(mapKey) > 0 ||
            /^(4k|2k|8k|蓝光|高清|标清|超清|流畅|原画|hd|sd|fhd|uhd)$/i.test(mapKey);
        if (isObj(entry) && defLike && !txt(entry.definition) &&
            !(isObj(entry.video_meta) && txt(entry.video_meta.definition)) &&
            !txt(entry.quality) && !txt(entry.quality_desc)) {
            entry = {};
            var ek, src = v[keys[i]];
            for (ek in src) if (Object.prototype.hasOwnProperty.call(src, ek)) entry[ek] = src[ek];
            entry.definition = mapKey;
        }
        out.push(entry);
    }
    return out;
}
function codecRaw(entry, meta) {
    var raw = trim(txt(meta.codec_type));
    if (!raw) raw = trim(txt(entry.codec_type));
    if (raw) return raw;
    var gear = String(txt(entry.gear_des_key)).toLowerCase();
    if (gear.indexOf('bytevc2') >= 0) return 'bytevc2';
    if (gear.indexOf('h265') >= 0 || gear.indexOf('hevc') >= 0) return 'h265';
    if (gear.indexOf('h264') >= 0 || gear.indexOf('avc1') >= 0) return 'h264';
    return '';
}
function codecName(raw) {
    raw = String(raw).toLowerCase();
    if (raw === 'bytevc1' || raw === 'h265' || raw === 'hevc') return 'hevc';
    if (raw === 'h264' || raw === 'avc') return 'h264';
    if (raw === 'bytevc2' || raw === 'bvc2' || raw === 'h266' || raw === 'vvc') return 'bytevc2';
    if (!raw) return 'hevc';
    return raw;
}
var HG_URL_SEED_CONST = unhex(
    '4dd4c2e6b83162090e52b3c7a6733ba4' + '1cb2462b829ab58a196b39db57177524' +
    'f49baf7f08e8d68d26a72e37c1a95a2f' + '1f05a51892aef2949732b62a38aadd58'
);
function urlB64Decode(value) {
    var s = trim(String(value || '')).replace(/\+/g, '-').replace(/\//g, '_');
    s = s.replace(/-/g, '+').replace(/_/g, '/');
    return b64dec(s);
}
function bytesToText(bytes) {
    var out = '', i = 0, b, cp;
    while (i < bytes.length) {
        b = bytes[i++];
        if (b < 0x80) out += String.fromCharCode(b);
        else if (b >= 0xc0 && b < 0xe0 && i < bytes.length) {
            out += String.fromCharCode(((b & 31) << 6) | (bytes[i++] & 63));
        } else if (b >= 0xe0 && b < 0xf0 && i + 1 < bytes.length) {
            out += String.fromCharCode(((b & 15) << 12) | ((bytes[i++] & 63) << 6) | (bytes[i++] & 63));
        } else if (b >= 0xf0 && i + 2 < bytes.length) {
            cp = ((b & 7) << 18) | ((bytes[i++] & 63) << 12) | ((bytes[i++] & 63) << 6) | (bytes[i++] & 63);
            cp -= 0x10000;
            out += String.fromCharCode(0xd800 + (cp >> 10), 0xdc00 + (cp & 1023));
        } else out += '\ufffd';
    }
    return out;
}
function mediaUrl(raw, seed) {
    raw = trim(raw);
    if (!raw) return '';
    if (raw.indexOf('http://') === 0 || raw.indexOf('https://') === 0) return raw;
    var bytes = urlB64Decode(raw), j, text;
    if (!bytes.length) return '';
    if (bytes[0] === 0xa8) {
        if (bytes.length < 20 || bytes[2] !== 1 || bytes[3] !== 0 || (bytes.length - 4) % 16 !== 0) return '';
        var seedBytes = urlB64Decode(seed || '');
        if (!seedBytes.length) return '';
        var first = sha512(seedBytes), keyMat = sha512(first.concat(HG_URL_SEED_CONST));
        var plain = aesCbcDecryptRaw(bytes.slice(4), keyMat.slice(0, 16), keyMat.slice(16, 32));
        var pad = plain.length ? plain[plain.length - 1] : 0;
        if (pad > 0 && pad <= 16) plain = plain.slice(0, plain.length - pad);
        text = bytesToText(plain);
    } else {
        text = bytesToText(bytes);
    }
    text = trim(text.replace(/\u0000+$/g, ''));
    return (text.indexOf('http://') === 0 || text.indexOf('https://') === 0) ? text : '';
}
function arrange(candidates, limit) {
    var sorted = candidates.slice(), preferred = [], higher = [], i;
    sorted.sort(function (a, b) {
        var qa = a.quality(), qb = b.quality();
        if (qa !== qb) return qb - qa;
        return b.rank - a.rank;
    });
    for (i = 0; i < sorted.length; i++) {
        if (sorted[i].quality() === 0 || sorted[i].quality() <= limit) preferred.push(sorted[i]);
        else higher.push(sorted[i]);
    }
    if (preferred.length === 0) return higher;
    return preferred.concat(higher);
}
function fallbackAPIURL(model) {
    var raw = model && model.fallback_api, url;
    if (isObj(raw)) raw = raw.fallback_api;
    url = txt(raw);
    if (!url || url.indexOf('https://') !== 0 || /[^!-~]/.test(url)) return '';
    var q = url.indexOf('?'), base = q >= 0 ? url.slice(0, q) : url, query = q >= 0 ? url.slice(q + 1) : '';
    var parts = query ? query.split('&') : [], out = [], i, key, hit = false;
    for (i = 0; i < parts.length; i++) {
        key = parts[i].split('=')[0];
        if (key === 'codec_type') { out.push('codec_type=3'); hit = true; }
        else if (parts[i]) out.push(parts[i]);
    }
    if (!hit) out.push('codec_type=3');
    return base + '?' + out.join('&');
}
function playbackCandidate(entry, seed, keyMat) {
    if (!isObj(entry)) return null;
    if (keyMat && !txt(entry.gear_des_key) && !txt(entry.check_info)) { /* keep set-level markers */ }
    var vm = isObj(entry.video_meta) ? entry.video_meta : {};
    var meta = {
        vwidth: vm.vwidth !== undefined ? vm.vwidth : entry.vwidth,
        vheight: vm.vheight !== undefined ? vm.vheight : entry.vheight,
        definition: vm.definition !== undefined ? vm.definition : entry.definition,
        bitrate: vm.bitrate !== undefined ? vm.bitrate : entry.bitrate,
        codec_type: vm.codec_type !== undefined ? vm.codec_type : entry.codec_type
    };
    var ei = isObj(entry.encrypt_info) ? entry.encrypt_info : {};
    var enc = {
        encrypt: ei.encrypt !== undefined ? ei.encrypt : entry.encrypt,
        encrypt_raw: isObj(entry.encrypt_info) ? null : entry.encrypt_info,
        spade_a: ei.spade_a !== undefined ? ei.spade_a : entry.spade_a,
        encryption_method: ei.encryption_method !== undefined ? ei.encryption_method : entry.encryption_method,
        kid: ei.kid !== undefined ? ei.kid : entry.kid
    };
    var url = mediaUrl(txt(entry.main_url), seed);
    if (!url) url = mediaUrl(txt(entry.backup_url), seed);
    if (!url) url = mediaUrl(txt(entry.backup_url_1), seed) || mediaUrl(txt(entry.backup_url_2), seed);
    if (!url) return null;
    var w = num(meta.vwidth), h = num(meta.vheight);
    if (w <= 0 && h > 0) w = Math.round(h * 16 / 9);
    if (h <= 0 && w > 0) h = Math.round(w * 9 / 16);
    if (w <= 0 || h <= 0) return null;
    var def = trim(txt(meta.definition) || txt(entry.definition));
    if (!def) def = trim(txt(vm.quality) || txt(entry.quality) || txt(entry.quality_desc));
    var rank = shortSide(w, h);
    if (rank === 0) rank = definitionNumber(def);
    var keyHex = '', kidHex = '';
    var hasEncMarker = txt(enc.spade_a) !== '' || txt(enc.encryption_method) !== '' || txt(enc.kid) !== '' ||
        (enc.encrypt_raw !== null && enc.encrypt_raw !== undefined && enc.encrypt_raw !== '');
    var encrypted = enc.encrypt !== undefined && enc.encrypt !== null && enc.encrypt !== ''
        ? truthy(enc.encrypt) : hasEncMarker;
    if (encrypted) {
        if (!txt(enc.spade_a)) return null;
        try { keyHex = hex(spadeKey(txt(enc.spade_a))); }
        catch (_) { return null; }
        if (!/^[0-9a-fA-F]{32}$/.test(keyHex)) return null;
        if (/^[0-9a-fA-F]{32}$/.test(txt(enc.kid))) kidHex = txt(enc.kid).toLowerCase();
    }
    var vtype = trim(txt(vm.vtype) || txt(entry.vtype)).toLowerCase();
    var range = isObj(entry.base_range_info) ? entry.base_range_info : {};
    return {
        def: def, width: w, height: h, rank: rank, bitrate: num(vm.bitrate !== undefined ? vm.bitrate : entry.bitrate),
        codec: codecName(codecRaw(entry, { codec_type: meta.codec_type })), url: url, encrypted: encrypted,
        keyHex: keyHex, kidHex: kidHex, dash: vtype === 'dash',
        initRange: txt(range.init_range), indexRange: txt(range.index_range),
        quality: (function (d, r) { return function () { var n = definitionNumber(d); return n > 0 ? n : r; }; }(def, rank))
    };
}
function hasDecodableCandidates(cands) {
    for (var i = 0; i < cands.length; i++) if (cands[i].codec !== 'bytevc2') return true;
    return false;
}
function hasDecodableStreams(streams) {
    if (!isArr(streams)) return false;
    for (var i = 0; i < streams.length; i++) if (streams[i] && streams[i].codec !== 'bytevc2') return true;
    return false;
}
// Progress-bar preview sprite (big_thumbs). The upstream serves a single
// sheet (HEIF/JPEG) plus its grid geometry; the client downloads and slices
// it, so only the address and layout belong to the plan contract.
function thumbStrip(model) {
    if (!isObj(model)) return null;
    var list = isArr(model.big_thumbs) ? model.big_thumbs : [], first = null, i;
    for (i = 0; i < list.length; i++) {
        if (isObj(list[i])) { first = list[i]; break; }
    }
    if (!first) return null;
    var url = trim(txt(first.img_url));
    if (!url && isArr(first.img_urls) && first.img_urls.length) url = trim(txt(first.img_urls[0]));
    if (!url) return null;
    url = httpsUrl(url);
    if (!/^https:\/\//i.test(url)) return null;
    var cols = num(first.img_x_len); if (cols <= 0) cols = 10;
    var rows = num(first.img_y_len); if (rows <= 0) rows = 1;
    var tileW = num(first.img_x_size); if (tileW <= 0) tileW = 240;
    var tileH = num(first.img_y_size); if (tileH <= 0) tileH = 136;
    if (cols > 64 || rows > 64 || tileW > 4096 || tileH > 4096) return null;
    var interval = floatOf(first.interval);
    if (interval < 0) interval = 0;
    return {
        url: url, cols: cols, rows: rows, count: cols * rows,
        tile_width: tileW, tile_height: tileH, interval_sec: interval
    };
}
function planFromModel(st, model) {
    var seed = txt(model && model.key_seed), list = videoEntries(model.video_list), cands = [], i, entry, alt, q;
    for (i = 0; i < list.length; i++) {
        entry = playbackCandidate(list[i], seed, false);
        if (entry) cands.push(entry);
    }
    // Full-length titles arrive as a segmented (DASH) model: dynamic video
    // renditions plus a separate audio track, with video_list empty or only
    // placeholders/undecodable codecs. Prefer the dynamic set only when it has
    // a decodable stream (or the primary set has none).
    var dyn = isObj(model && model.dynamic_video) ? model.dynamic_video : null;
    var audioMeta = null;
    if (dyn) {
        var altList = videoEntries(dyn.dynamic_video_list), altCands = [];
        for (i = 0; i < altList.length; i++) {
            entry = playbackCandidate(altList[i], seed, true);
            if (entry) altCands.push(entry);
        }
        // Match MyDouyin: dynamic renditions are a fallback for an empty or
        // entirely-undecodable static list. Replacing a populated static list
        // with a single-rendition dynamic set hid the other qualities.
        if (altCands.length && (!cands.length ||
            (!hasDecodableCandidates(cands) && hasDecodableCandidates(altCands)))) {
            cands = altCands;
            var auList = isArr(dyn.dynamic_audio_list) ? dyn.dynamic_audio_list : [];
            if (auList.length && isObj(auList[0])) {
                var au = auList[0], auMain = mediaUrl(txt(au.main_url), seed);
                var auBackup = mediaUrl(txt(au.backup_url), seed) || mediaUrl(txt(au.backup_url_1), seed) || mediaUrl(txt(au.backup_url_2), seed);
                if (auMain) {
                    var ar = isObj(au.base_range_info) ? au.base_range_info : {};
                    audioMeta = {
                        audio_url: auMain,
                        audio_backup_url: auBackup && auBackup !== auMain ? auBackup : '',
                        audio_init_range: txt(ar.init_range),
                        audio_index_range: txt(ar.index_range)
                    };
                }
            }
        }
    }
    if (!cands.length) return fail('unsupported', 'source returned no playable stream');
    // Keep every source rendition (including VVC/HEVC/H.264 variants) so the
    // host quality picker can decide what its decoder supports. Collapse only
    // exact codec+definition duplicates, keeping the highest bitrate.
    var dedup = [], seenCands = {};
    for (i = 0; i < cands.length; i++) {
        var cand = cands[i];
        var ckey = cand.codec + '|' + (cand.def || String(cand.quality())).replace(/^\s+|\s+$/g, '').toLowerCase() + '|' + cand.height;
        if (!Object.prototype.hasOwnProperty.call(seenCands, ckey)) { seenCands[ckey] = dedup.length; dedup.push(cand); }
        else if (cand.bitrate > dedup[seenCands[ckey]].bitrate) dedup[seenCands[ckey]] = cand;
    }
    cands = dedup;
    var requested = 0;
    q = String(txt(st.args.quality)).toLowerCase().replace(/^\s+|\s+$/g, '');
    if (q && q !== 'auto') requested = definitionNumber(q);
    var maxQuality = 0;
    for (i = 0; i < cands.length; i++) if (cands[i].quality() > maxQuality) maxQuality = cands[i].quality();
    var limit = maxQuality > 0 ? maxQuality : 1080;
    if (requested > 0) limit = requested;
    if (num(st.args.max_height) > 0 && num(st.args.max_height) < limit) limit = num(st.args.max_height);
    var selected = arrange(cands, limit), streams = [], usedIds = {}, decryption = { location: 'none', scheme: 'none', required: false };
    var sharedDec = null, decMixed = false;
    for (i = 0; i < selected.length; i++) {
        var c = selected[i], sid = c.def || String(c.quality()), baseSid = sid, sidN = 1;
        while (usedIds[sid]) sid = baseSid + '_' + (++sidN);
        usedIds[sid] = 1;
        c.streamId = sid;
        var streamDec = c.encrypted && c.keyHex
            ? { location: 'client', scheme: 'cenc-ctr', algorithm: 'cenc-aes-ctr', required: true, key_hex: c.keyHex, iv_size: 8 }
            : { location: 'none', scheme: 'none', required: false };
        if (c.keyHex && c.kidHex) streamDec.kid_hex = c.kidHex;
        if (!sharedDec) sharedDec = streamDec;
        else if (sharedDec.location !== streamDec.location || sharedDec.key_hex !== streamDec.key_hex ||
            sharedDec.kid_hex !== streamDec.kid_hex) decMixed = true;
        streams.push({
            id: sid, quality: baseSid,
            url: c.url, protocol: 'http', container: 'mp4', codec: c.codec,
            mime_type: 'video/mp4', width: c.width, height: c.height,
            decryption: streamDec
        });
    }
    if (sharedDec && !decMixed) decryption = sharedDec;
    var expires = num(model.url_expire);
    if (expires <= nowSec() || expires > 253402300799) expires = nowSec() + 21600;
    var duration = Math.floor(floatOf(model.video_duration) * 1000);
    if (duration <= 0) duration = st.durationMs || 0;
    var data = {
        source: SOURCE_ID, item_id: st.itemId, episode_id: st.episodeId,
        expires_at: expires, streams: streams, decryption: decryption
    };
    if (st.nextEp) data.next_episode_id = st.nextEp;
    if (duration > 0) data.duration_ms = duration;
    var extraMeta = null;
    if (audioMeta) extraMeta = audioMeta;
    var anyDash = false, rangeMeta = [];
    for (i = 0; i < selected.length; i++) {
        if (selected[i].dash || selected[i].initRange || selected[i].indexRange) {
            anyDash = true;
            rangeMeta.push({ id: selected[i].streamId || selected[i].def || String(selected[i].quality()), dash: !!selected[i].dash,
                init_range: selected[i].initRange || '', index_range: selected[i].indexRange || '' });
        }
    }
    if (anyDash) {
        if (!extraMeta) extraMeta = {};
        extraMeta.dash = true;
        extraMeta.dash_ranges = rangeMeta;
    }
    var thumbs = thumbStrip(model);
    if (thumbs) {
        if (!extraMeta) extraMeta = {};
        extraMeta.thumbs = thumbs;
    }
    if (extraMeta) data.extra = extraMeta;
    return ok(data);
}

/* ---------------------------------------------------------------- extended read API (discover, search, rank, filters, calendar) */
var HG_API_HOSTS = ['api5-normal-sinfonlinea.fqnovel.com', 'api5-normal-sinfonlinec.fqnovel.com', 'reading.snssdk.com'];
var HG_COMMENT_HOST = 'api5-normal-sinfonlineb.fqnovel.com';
var HG_PATH_DISCOVER = '/reading/bookapi/bookmall/tab/v';
var HG_PATH_CELL_CHANGE = '/reading/bookapi/bookmall/cell/change/v';
var HG_PATH_SUGGEST = '/reading/bookapi/search/suggest/v1/';
var HG_PATH_SHORT_RANK = '/reading/bookapi/bookmall/cell/change/v1/';
var HG_PATH_SHORT_FILTER = '/reading/distribution/category/landpage/v1/';
var HG_PATH_NEW_RELEASES = '/reading/user/subscribe/list/v1/';
var HG_PATH_PLAN = '/reading/bookapi/plan/v1/';
var HG_PATH_USER_INFO = '/reading/user/info/v1/';
var HG_PATH_ACCOUNT_INFO = '/passport/account/info/v2/';
var HG_PATH_COMMENT_REPORT = '/novel/commentapi/comment/report/v1/';
var HG_PATH_EMOTICON = '/reading/ugc/comment/emoticon/v';
var HG_PATH_EMOTICON_COLLECT = '/reading/ugc/comment/emoticon/collect/v';
var HG_PATH_UPLOAD_PICTURE = '/reading/reader/upload/picture/';
var HG_PATH_PROGRESS_GET = '/reading/bookapi/read_progress/get/v';
var HG_PATH_PROGRESS_LIST = '/reading/bookapi/read_progress/list/v';
var HG_PATH_SHELF_LIST = '/reading/bookapi/bookshelf/video/list/v';
var HG_PATH_SHELF_UPDATE = '/reading/bookapi/bookshelf/video/update/v';
var HG_PATH_BOOK_PACK = '/reading/distribution/book_pack_fields/v1/';
var HG_PATH_HISTORY_LIST = '/reading/bookapi/read_history/list/v';
var HG_PATH_HISTORY_UPDATE = '/reading/bookapi/read_history/update/v';
var HG_PATH_PROGRESS_UPLOAD = '/reading/bookapi/read_progress/upload/v1/';
var HG_PROGRESS_COOLDOWN_UNTIL = {};
function hgProgressCooldownKey(st) { return hgCloudAuthKey(st); }
function hgProgressCooldown(top, st) {
    var raw = (isObj(top) ? (txt(top.message) + ' ' + txt(top.data && top.data.message)) : '') || '';
    var m = /"?min_ban_time"?\s*[:=]\s*(\d+)/.exec(raw);
    var seconds = m ? parseInt(m[1], 10) : 60;
    if (!isFinite(seconds) || seconds <= 0) seconds = 60;
    HG_PROGRESS_COOLDOWN_UNTIL[hgProgressCooldownKey(st)] = (new Date()).getTime() + seconds * 1000;
}
function hgProgressCooling(st) {
    return (HG_PROGRESS_COOLDOWN_UNTIL[hgProgressCooldownKey(st)] || 0) > (new Date()).getTime();
}
var HG_PATH_LIKE_LIST = '/reading/ugc/action/mget/v';
var HG_PATH_ARTICLE_ACTION = '/novel/articleapi/do_action/v1/';
var HG_PATH_FOLLOW_LIST = '/novel/articleapi/relation/get_user_action/v1/';
var HG_PATH_SUBSCRIBE_LIST = '/reading/user/subscribe/list/v1/';
var HG_PATH_SUBSCRIBE_DELETE = '/reading/user/subscribe/delete/v';
var HG_PATH_SHARE_SHORT = '/reading/user/share/short_url/';
var HG_PATH_UNCOVER_SUB = '/reading/bookapi/search/uncover_subscribe/v';
var HG_PATH_ALBUM = '/novel/player/album_detail/v1/';
var HG_PATH_SERIES = '/novel/player/video_detail/v1/';
var HG_PATH_SERIES_BATCH = '/novel/player/multi_video_detail/player/v1';
var HG_PATH_PROFILE = '/reading/user/profile/get/v1/';
var HG_PATH_USER_PROFILE = '/novel/commentapi/user/profile/';
var HG_EXT_OPS = {
    feed: 1, hero: 1, suggest: 1, rank: 1, rank_meta: 1, 'new': 1, calendar: 1,
    category: 1, category_meta: 1, album: 1, related: 1, comments: 1, comments_reply: 1, danmaku: 1,
    hot_search: 1, person: 1, person_works: 1, account: 1, related_works: 1,
    favorites: 1, history: 1, likes: 1, follows: 1, reservations: 1,
    like: 1, favorite: 1, follow: 1, reserve: 1, reserve_delete: 1, progress: 1, stats: 1, share: 1,
    comment_add: 1, comment_reply: 1, danmaku_send: 1, comment_delete: 1, comment_like: 1,
    report_comment: 1, emoticons: 1, upload_picture: 1, emojis: 1
};

function hgDevicePairs(d) {
    return {
        iid: d.InstallID, device_id: d.DeviceID, ac: 'wifi', channel: d.Channel,
        aid: '8662', app_name: 'novelread', cdid: d.CDID,
        version_code: '73932', version_name: '7.3.9.32', device_platform: 'android',
        os: 'android', ssmix: 'a', device_type: d.DeviceType, device_brand: d.DeviceBrand,
        language: 'zh', os_api: d.OSAPI, os_version: d.OSVersion,
        manifest_version_code: '73932', resolution: d.Resolution, dpi: d.DPI,
        update_version_code: '73932', host_abi: 'arm64-v8a', dragon_device_type: 'phone',
        pv_player: '73932', compliance_status: '0', need_personal_recommend: '1',
        player_so_load: '1', is_android_pad_screen: '0', openudid: d.OpenUDID
    };
}
function hgExtHosts(path) {
    return path.indexOf('/novel/commentapi/') === 0 ? [HG_COMMENT_HOST] : HG_API_HOSTS;
}
function hgV5ApiSign(method, path, params, bodyBytes, now, d, authCookie, authToken) {
    var off, rt, ts = 0, query = '', qh = null, digest = null;
    var bodyMD5 = bodyBytes && bodyBytes.length ? md5(bodyBytes) : zeros16();
    for (off = 0; off < 256; off++) {
        rt = now + off; ts = Math.floor(rt / 1000);
        params.ts = String(ts); params._rticket = String(rt);
        query = qencode(params);
        qh = sm3(utf8(query));
        digest = v5F13(qh, bodyMD5, ts);
        if (digest) break;
    }
    if (!digest) return null;
    var env = v5EnvFor(query, d.DeviceID);
    var rnd = { Message: rnd31(), Key: rnd31(), Packed: rnd31() };
    var flags = [0, 0, 0, 0, 0, 0, 0, 0];
    var input = { querySM3: qh, bodyMD5: bodyMD5, digest: digest, ts: ts };
    var medusa = v5Seal(v5BuildMessage(input, d.DeviceID, env, rnd, flags), input, rnd, flags);
    var headers = {
        'User-Agent': hgUserAgent(d, HG_VCODE),
        'Accept': 'application/json; charset=utf-8,application/x-protobuf',
        'Accept-Encoding': 'gzip',
        'Cookie': hgCookie(d, authCookie),
        'x-ss-dp': '8662',
        'x-khronos': String(ts),
        'x-helios': helios(ts, rnd32(), V5_LICENSE),
        'x-medusa': medusa,
        'x-gorgon': gorgonV5(query, ts, bodyBytes)
    };
    if (authToken) headers['x-tt-token'] = authToken;
    if (bodyBytes && bodyBytes.length) {
        headers['Content-Type'] = 'application/json; charset=utf-8';
        headers['x-ss-stub'] = hex(md5(bodyBytes)).toUpperCase();
    }
    return { query: query, ts: ts, headers: headers };
}
function hgApiStep(st, stage, method, path, params, bodyObj, hosts, hostIdx, extraHeaders) {
    var host = hosts[hostIdx % hosts.length], now = (new Date()).getTime();
    var bodyText = bodyObj ? JSON.stringify(bodyObj) : null;
    var bodyBytes = bodyText ? utf8(bodyText) : null;
    var authCookie = hgAuthCookie(st), authToken = hgAuthToken(st);
    if (authCookie && params && Object.prototype.hasOwnProperty.call(params, 'user_is_login') && params.user_is_login === '0') {
        params.user_is_login = '1';
    }
    var signed = hgV5ApiSign(method, path, params, bodyBytes, now, st.d, authCookie, authToken);
    if (!signed) return fail('upstream', 'request signature unavailable');
    if (extraHeaders) for (var eh in extraHeaders) if (Object.prototype.hasOwnProperty.call(extraHeaders, eh)) signed.headers[eh] = extraHeaders[eh];
    var request = { method: method, url: 'https://' + host + path + '?' + signed.query, headers: signed.headers };
    if (bodyText !== null) request.body = bodyText;
    st.stage = stage; st.hostIdx = hostIdx;
    return { type: 'http', request: request, state: st };
}
function hgApiFailure(st, res, hosts, reissue) {
    if (res.status === 401 || res.status === 403) return fail('unauthorized', '请先登录');
    if (res.status !== 200 && res.status !== 0) {
        if (st.hostIdx + 1 < hosts.length) return reissue(st, st.hostIdx + 1);
        return fail('upstream', 'source request failed');
    }
    var top = parseEnvelope(res.body);
    if (!top) {
        if (st.hostIdx + 1 < hosts.length) return reissue(st, st.hostIdx + 1);
        return fail('upstream', 'invalid source response');
    }
    var code = envCode(top);
    if (code !== 0) {
        if (code === '110001' && st.hostIdx + 1 < hosts.length) return reissue(st, st.hostIdx + 1);
        return mapCode(code);
    }
    return null;
}
function hgEncCursor(prefix, obj) {
    return prefix + b64(utf8(JSON.stringify(obj)));
}
function hgDecCursor(prefix, token) {
    if (!token) return {};
    var s = String(token);
    if (s.indexOf(prefix) !== 0) throw new Error('cursor');
    var bytes = b64dec(s.slice(prefix.length)), text = bytesToText(bytes);
    var out = JSON.parse(text);
    if (!isObj(out)) throw new Error('cursor');
    return out;
}
function hgFlatTags(v) {
    var out = [], seen = {}, i, x;
    function add(s) {
        s = trim(txt(s));
        if (s && !seen[s]) { seen[s] = 1; out.push(s); }
    }
    if (isArr(v)) {
        for (i = 0; i < v.length; i++) {
            x = v[i];
            if (isObj(x)) add(x.content || x.text || x.name || x.title);
            else add(x);
        }
    } else if (typeof v === 'string') {
        var parts = v.split(/[,，、;；|\/]+/);
        for (i = 0; i < parts.length; i++) add(parts[i]);
    }
    return out;
}
function isZeroEpisodeStatusText(raw) {
    var c = trim(txt(raw)).replace(/\s+/g, '');
    return c === '全0集' || c === '更新至0集' || c === '共0集' || c === '0集';
}
function hgStatusInfo(d, v) {
    var rawText = '';
    if (isObj(d)) rawText = trim(txt(d.episode_right_text) || txt(d.status_text) || txt(d.sub_info));
    if (!rawText && isObj(v)) rawText = trim(txt(v.episode_right_text) || txt(v.status_text) || txt(v.sub_info));
    var text = isZeroEpisodeStatusText(rawText) ? '' : rawText;
    var count = 0, hasCount = false;
    if (isObj(d) && (d.episode_cnt !== undefined || d.episode_count !== undefined)) {
        count = num(d.episode_cnt !== undefined ? d.episode_cnt : d.episode_count); hasCount = true;
    } else if (isObj(v) && (v.episode_cnt !== undefined || v.episode_count !== undefined)) {
        count = num(v.episode_cnt !== undefined ? v.episode_cnt : v.episode_count); hasCount = true;
    }
    var statusRaw;
    if (isObj(d) && d.series_status !== undefined && d.series_status !== null && d.series_status !== '') statusRaw = num(d.series_status);
    else if (isObj(v) && v.series_status !== undefined && v.series_status !== null && v.series_status !== '') statusRaw = num(v.series_status);
    var upcoming = hasCount && count <= 0 && !text;
    var finished;
    if (upcoming) {
        finished = false;
    } else {
        if (statusRaw !== undefined) {
            if (statusRaw === 1) finished = true;
            else if (statusRaw === 0 || statusRaw === 3 || statusRaw === 4) finished = false;
        }
        if (finished === undefined) {
            var raw = isObj(d) && d.finished !== undefined ? d.finished : (isObj(v) ? v.finished : undefined);
            if (raw !== undefined && raw !== null && raw !== '') finished = truthy(raw);
        }
        if (finished === undefined && text) {
            if (/\u672a\u5b8c\u7ed3|\u5373\u5c06\u5b8c\u7ed3|\u66f4\u65b0|\u8fde\u8f7d|\u9884\u7ea6/.test(text)) finished = false;
            else if (/\u5168\s*\d+\s*\u96c6|\u5171\s*\d+\s*\u96c6|\u5df2\u5b8c\u7ed3|\u5b8c\u7ed3/.test(text)) finished = true;
        }
    }
    return { text: text, finished: finished, upcoming: upcoming, statusRaw: statusRaw, count: count, hasCount: hasCount };
}
function hgApplyStatus(extra, d, v) {
    var info = hgStatusInfo(d, v), outText = info.text;
    if (!info.upcoming) delete extra.upcoming;
    if (info.upcoming) {
        extra.upcoming = true;
        extra.finished = false;
        extra.status = 0;
        extra.release_status = 'upcoming';
        if (!outText) outText = '\u6682\u672a\u4e0a\u7ebf';
    } else {
        if (info.statusRaw !== undefined) extra.series_status = info.statusRaw;
        if (info.finished !== undefined) {
            extra.finished = info.finished;
            extra.status = info.finished ? 1 : 0;
            extra.release_status = info.finished ? 'finished' : 'ongoing';
        }
        if (!outText && info.hasCount && info.count > 0 && info.finished !== undefined) {
            outText = info.finished ? ('\u5168' + info.count + '\u96c6') : ('\u66f4\u65b0\u81f3' + info.count + '\u96c6');
        } else if (!outText && info.statusRaw !== undefined) {
            if (info.statusRaw === 3) outText = '\u4eca\u65e5\u66f4\u65b0';
            else if (info.statusRaw === 4) outText = '\u5df2\u505c\u66f4';
            else if (info.statusRaw === 0) outText = '\u8fde\u8f7d\u4e2d';
            else if (info.statusRaw === 1) outText = '\u5df2\u5b8c\u7ed3';
        }
    }
    if (outText) extra.status_text = outText;
    else if (isZeroEpisodeStatusText(extra.status_text)) delete extra.status_text;
    return outText;
}
function cleanNovelId(raw) {
    var id = trim(txt(raw));
    return (!id || id === '0') ? '' : id;
}
function novelStatusNum(raw) {
    if (raw === undefined || raw === null || raw === '') return -1;
    var n = num(raw);
    return (n === 0 || n === 1 || n === 3) ? n : -1;
}
function hgAddSeries(v, out, seen) {
    if (!isObj(v)) return;
    var d = v;
    if (isObj(v.video_detail)) d = v.video_detail;
    else if (isObj(v.video_data)) d = v.video_data;
    else if (isObj(v.subscribe_data)) d = v.subscribe_data;
    var id = txt(v.series_id_str) || txt(v.series_id) || txt(d.series_id_str) || txt(d.series_id) || txt(v.item_id) || txt(d.item_id);
    var title = trim(txt(v.series_title) || txt(v.title) || txt(d.series_title) || txt(d.title) || txt(v.name) || txt(d.name));
    if (!id || !title) return;
    if (id === '0') return;
    if (!isObj(v.video_detail) && !isObj(v.video_data) && !isObj(v.subscribe_data)) {
        if (!(txt(v.series_id) || txt(v.series_id_str) || txt(d.series_id) || txt(d.series_id_str) || (txt(d.item_id) && txt(d.name)))) return;
    }
    if (seen[id]) return;
    seen[id] = 1;
    var cover = txt(d.series_cover) || txt(v.series_cover) || txt(d.cover) || txt(d.cover_url) || txt(v.cover) || txt(v.cover_url) || txt(v.thumb_url) || txt(d.thumb_url);
    if (!cover && isArr(d.video_list) && d.video_list[0]) cover = txt(d.video_list[0].cover);
    var desc = txt(d.series_intro) || txt(d.video_desc) || txt(d.intro) || txt(v.video_desc) || txt(v.intro) || txt(v.item_desc);
    var cnt = num(d.episode_cnt) || num(d.episode_count) || num(v.episode_cnt) || num(v.episode_count);
    if (!cnt && isArr(d.video_list)) cnt = d.video_list.length;
    var tags = hgFlatTags(d.series_sub_title_list || d.tags || v.categories || v.rec_tags || v.tags);
    var extra = {};
    var ct = num(d.content_type) || num(v.content_type);
    if (ct) extra.content_type = ct;
    if (d.series_status !== undefined) extra.series_status = num(d.series_status);
    var hot = txt(d.hot_score) || txt(v.rec_text) || txt(v.RecText) || txt(v.expected_rec_text) || txt(v.sub_info);
    if (hot) extra.heat = hot;
    var likeCount = num(d.digged_count) || num(v.digged_count) || num(d.digg_cnt) || num(v.digg_cnt);
    var commentCount = num(d.comment_count) || num(v.comment_count) || num(d.comment_cnt) || num(v.comment_cnt);
    var followCount = num(d.followed_cnt) || num(v.followed_cnt) || num(d.follow_count) || num(v.follow_count);
    var countList = isArr(d.video_list) ? d.video_list : (isArr(v.video_list) ? v.video_list : []);
    if (countList.length && isObj(countList[0])) {
        if (!likeCount) likeCount = num(countList[0].digged_count) || num(countList[0].digg_cnt);
        if (!commentCount) commentCount = num(countList[0].comment_count) || num(countList[0].comment_cnt);
    }
    if (d.followed_cnt !== undefined || v.followed_cnt !== undefined) extra.follow_count = followCount;
    if (likeCount) extra.like_count = likeCount;
    if (commentCount) extra.comment_count = commentCount;
    if (d.digg_cnt !== undefined || v.digg_cnt !== undefined) extra.digg_count = num(d.digg_cnt) || num(v.digg_cnt);
    var feedLiked = d.user_digg !== undefined ? d.user_digg : v.user_digg;
    if (feedLiked !== undefined) extra.liked = truthy(feedLiked);
    var feedFollowed = d.followed !== undefined ? d.followed : v.followed;
    if (feedFollowed !== undefined) extra.followed = truthy(feedFollowed);
    if (d.series_play_cnt !== undefined || v.series_play_cnt !== undefined) {
        extra.play_count = num(d.series_play_cnt) || num(v.series_play_cnt);
    }
    if (d.related_album_id) extra.album_id = txt(d.related_album_id);
    if (d.is_multi_season !== undefined) extra.multi_season = truthy(d.is_multi_season);
    if (d.season_index !== undefined) extra.season_index = num(d.season_index);
    var statusText = hgApplyStatus(extra, d, v);
    if (v.is_online !== undefined) extra.online = truthy(v.is_online);
    var when = num(v.schedule_publish_time) || num(v.expected_publish_time);
    if (when) extra.publish_at = when;
    if (d.series_id || d.series_id_str) {
        var addNovelId = cleanNovelId(d.related_novel_book_id);
        if (addNovelId) extra.related_novel_book_id = addNovelId;
    }
    var subtitleList = d.series_sub_title_list || v.series_sub_title_list;
    if (isArr(subtitleList)) extra.sub_titles = hgFlatTags(subtitleList);
    var vlist = isArr(d.video_list) ? d.video_list : (isArr(v.video_list) ? v.video_list : []);
    if (vlist.length && isObj(vlist[0])) {
        var firstVid = txt(vlist[0].vid) || txt(vlist[0].video_id) || txt(vlist[0].episode_id);
        if (firstVid) {
            extra.vid = firstVid;
            extra.episode_id = firstVid;
            if (vlist[0].vid_index !== undefined) extra.vid_index = num(vlist[0].vid_index) || 1;
        }
    }
    var item = {
        source: SOURCE_ID, id: String(id), item_id: String(id), type: 'series',
        title: title, cover: jpegCover(cover), description: desc || '',
        episode_count: cnt, badges: statusText ? [statusText] : [], tags: tags, extra: extra
    };
    out.push(item);
}
function hgWalkSeries(node, out, seen) {
    if (isArr(node)) {
        for (var i = 0; i < node.length; i++) hgWalkSeries(node[i], out, seen);
        return;
    }
    if (!isObj(node)) return;
    if (isObj(node.video_detail) || isObj(node.video_data) || isObj(node.subscribe_data)) hgAddSeries(node, out, seen);
    else if ((txt(node.series_id) || txt(node.series_id_str)) && (txt(node.title) || txt(node.series_title))) hgAddSeries(node, out, seen);
    else if (txt(node.item_id) && (txt(node.name) || txt(node.title)) && (node.is_online !== undefined || node.sub_info !== undefined)) hgAddSeries(node, out, seen);
    for (var k in node) {
        if (!Object.prototype.hasOwnProperty.call(node, k)) continue;
        if (k === 'video_list' || k === 'video_detail' || k === 'subscribe_data' || k === 'episodes' || k === 'episode' || k === 'ugc_user_data') continue;
        if (isObj(node[k]) || isArr(node[k])) hgWalkSeries(node[k], out, seen);
    }
}
function hgSeriesList(node) {
    var out = [], seen = {};
    hgWalkSeries(node, out, seen);
    return out;
}
function discoverChannel(name) {
    switch (trim(String(name || ''))) {
        case '': case '推荐': case 'recommend': case 'all': case 'home':
            return { name: '推荐', req: '-1', resp: 16, bottom: '7' };
        case '漫剧': case 'motion': case 'comic':
            return { name: '漫剧', req: '36', resp: 36, bottom: '7' };
        case '真人剧': case 'live': case 'short_play':
            return { name: '真人剧', req: '39', resp: 39, bottom: '7' };
        case '找剧': return { name: '找剧', req: '8', resp: 8, bottom: '0' };
        case '首页真人剧': return { name: '首页真人剧', req: '38', resp: 38, bottom: '0' };
        case '首页漫剧': return { name: '首页漫剧', req: '32', resp: 32, bottom: '0' };
        case '电影': return { name: '电影', req: '14', resp: 14, bottom: '0' };
        case '听书': return { name: '听书', req: '5', resp: 5, bottom: '0' };
        case '小说': return { name: '小说', req: '2', resp: 2, bottom: '0' };
        case '社区': return { name: '社区', req: '33', resp: 33, bottom: '10' };
        case '漫画': return { name: '漫画', req: '9', resp: 9, bottom: '0' };
        case '大视听': return { name: '大视听', req: '19', resp: 19, bottom: '0' };
        case '经典': return { name: '经典', req: '11', resp: 11, bottom: '0' };
        case '知识': return { name: '知识', req: '12', resp: 12, bottom: '0' };
        default: return { name: '推荐', req: '-1', resp: 16, bottom: '7' };
    }
}
function hgFindContinuation(cells, tabType, template) {
    var best = null, fallback = null;
    function walk(list) {
        if (!isArr(list)) return;
        for (var i = 0; i < list.length; i++) {
            var cell = list[i];
            if (!isObj(cell)) continue;
            var id = txt(cell.cell_id_str) || txt(cell.cell_id);
            var show = num(cell.show_type);
            if (id && show) {
                var obj = { cell: id, session: '', template: template ? String(template) : '', show: String(show), tab: String(tabType), offset: '0' };
                if (isArr(cell.cell_data) && cell.cell_data.length && !best) best = obj;
                else if (!fallback) fallback = obj;
            }
            if (isArr(cell.cell_data)) walk(cell.cell_data);
        }
    }
    walk(cells);
    return best || fallback;
}
function feedCellIssue(st, stage, cur, hostIdx) {
    var params = hgDevicePairs(st.d);
    params.cell_id = cur.cell; params.offset = cur.offset || '0'; params.limit = '20';
    params.change_type = '0'; params.tab_type = cur.tab; params.show_type = cur.show;
    params.client_req_type = '2'; params.session_id = cur.session || '';
    if (cur.template) params.client_template = cur.template;
    return hgApiStep(st, stage, 'GET', HG_PATH_CELL_CHANGE, params, null, HG_API_HOSTS, hostIdx);
}
function feedIssue(st, hostIdx) {
    var d = st.d, cur = st.feedCur;
    if (cur) return feedCellIssue(st, 'x_feed_more', cur, hostIdx);
    var ch = discoverChannel(st.channel);
    var params = hgDevicePairs(d);
    params.tab_type = ch.req; params.offset = '0'; params.client_req_type = '3';
    params.bottom_tab_type = ch.bottom; params.bottom_tab_type_list = '7,0,1,2,3,4';
    return hgApiStep(st, 'x_feed', 'GET', HG_PATH_DISCOVER, params, null, HG_API_HOSTS, hostIdx);
}
function feedParsePage(st, data, isMore) {
    var ch = discoverChannel(st.channel), items, hasMore = false, nextOffset = 0, session = '';
    if (isMore) {
        items = hgSeriesList(data.cell_view || {});
        hasMore = truthy(data.has_more);
        nextOffset = num(data.next_offset);
        session = txt(data.session_id);
        var prev = st.feedCur || { offset: '0' };
        var next = null;
        if (hasMore && nextOffset > num(prev.offset) && items.length) {
            next = { cell: prev.cell, session: session || prev.session || '', template: prev.template || '', show: prev.show, tab: prev.tab, offset: String(nextOffset) };
            st.feedCur = next;
        } else st.feedCur = null;
        return { data: { items: items, has_more: !!next, next_cursor: next ? hgEncCursor('d1.', next) : '', total: 0 } };
    }
    var tabs = isArr(data.tab_item) ? data.tab_item : [], chosen = null, i;
    for (i = 0; i < tabs.length; i++) {
        if (isObj(tabs[i]) && num(tabs[i].tab_type) === ch.resp) { chosen = tabs[i]; break; }
    }
    if (!chosen && ch.resp !== 16) return { data: { items: [], has_more: false, next_cursor: '', total: 0 } };
    if (!chosen) chosen = tabs.length ? tabs[0] : {};
    items = hgSeriesList(chosen.cell_data || {});
    var cont = hgFindContinuation(chosen.cell_data || [], chosen.tab_type || ch.resp, chosen.client_template);
    if (cont && items.length) {
        cont.session = txt(chosen.session_id);
        // New hosts return the discover cards immediately and fetch the large
        // cell/change continuation as the next page, so first playback no longer
        // waits for two sequential upstream requests + a ~2 MB JSON parse.
        if ((st.op === 'feed' || st.op === 'hero') && truthy(st.args.__feed_fast)) {
            st.feedCur = cont;
            return { data: { items: items, has_more: true, next_cursor: hgEncCursor('d1.', cont), total: 0 } };
        }
        // Legacy hosts: pull the first unlimited cell/change page and merge it
        // before returning.
        st.feedCont = cont;
        st.feedBaseItems = items;
        return feedCellIssue(st, 'x_feed_preload', cont, 0);
    }
    st.feedCur = null;
    return { data: { items: items, has_more: false, next_cursor: '', total: 0 } };
}
function onFeedPreload(st, res) {
    var cont = st.feedCont, base = isArr(st.feedBaseItems) ? st.feedBaseItems : [], hostIdx = st.hostIdx || 0;
    var top = null, okEnvelope = false, retry = false;
    if (res.status === 200 || res.status === 0) {
        top = parseEnvelope(res.body);
        if (top) {
            var code = envCode(top);
            if (code === 0) okEnvelope = true;
            else if (code === '110001') retry = true;
        } else retry = true;
    } else retry = true;
    if (retry && hostIdx + 1 < HG_API_HOSTS.length) {
        return feedCellIssue(st, 'x_feed_preload', cont, hostIdx + 1);
    }
    var merged = base.slice(), seen = {}, i, id;
    for (i = 0; i < merged.length; i++) if (merged[i] && merged[i].id) seen[merged[i].id] = 1;
    var next = null;
    if (okEnvelope) {
        var data = isObj(top.data) ? top.data : {}, more = hgSeriesList(data.cell_view || {});
        for (i = 0; i < more.length; i++) {
            id = more[i] && more[i].id;
            if (id && !seen[id]) { seen[id] = 1; merged.push(more[i]); }
        }
        var hasMore = truthy(data.has_more), nextOffset = num(data.next_offset), session = txt(data.session_id);
        if (hasMore && nextOffset > 0 && more.length) {
            next = { cell: cont.cell, session: session || cont.session || '', template: cont.template || '', show: cont.show, tab: cont.tab, offset: String(nextOffset) };
            st.feedCur = next;
        } else {
            st.feedCur = null;
        }
    } else {
        // A preload failure must not cost the caller the base cards; keep
        // the original continuation cursor so scrolling can retry later.
        next = { cell: cont.cell, session: cont.session || '', template: cont.template || '', show: cont.show, tab: cont.tab, offset: '0' };
        st.feedCur = next;
    }
    var out = { items: merged, has_more: !!next, next_cursor: next ? hgEncCursor('d1.', next) : '', total: 0 };
    if (st.op === 'hero') return ok({ items: out.items.slice(0, 10) });
    return ok(out);
}
function onFeed(st, res) {
    if (st.stage === 'x_feed_preload') return onFeedPreload(st, res);
    var err = hgApiFailure(st, res, HG_API_HOSTS, feedIssue);
    if (err) return err;
    var top = parseEnvelope(res.body), data = isObj(top.data) ? top.data : {};
    var page = feedParsePage(st, data, st.stage === 'x_feed_more');
    if (page && page.type === 'http') return page;
    if (st.op === 'hero') return ok({ items: page.data.items.slice(0, 10) });
    return ok(page.data);
}
function issueSuggest(st, hostIdx) {
    var params = hgDevicePairs(st.d);
    params.q = st.q; params.count = '10'; params.search_source = '1'; params.user_is_login = '0';
    return hgApiStep(st, 'x_suggest', 'GET', HG_PATH_SUGGEST, params, null, HG_API_HOSTS, hostIdx);
}
function uniqueWords(values) {
    var out = [], seen = {}, i, w;
    for (i = 0; i < values.length; i++) {
        w = trim(txt(values[i]));
        if (w && !seen[w]) { seen[w] = 1; out.push(w); }
    }
    return out;
}
function suggestWords(data) {
    var out = [], i, r, lists = [data.query_result_v2, data.suggest_result];
    for (var l = 0; l < lists.length; l++) {
        if (!isArr(lists[l])) continue;
        for (i = 0; i < lists[l].length; i++) {
            r = lists[l][i];
            if (isObj(r)) out.push(r.name || r.keyword || r.text || r.word);
        }
        out = uniqueWords(out);
        if (out.length) return out;
    }
    if (isArr(data.query_result)) return uniqueWords(data.query_result);
    return [];
}
function suggestItems(data) {
    var out = [], seen = {}, i, r, v, l, lists = [data.query_result_v2, data.suggest_result];
    for (l = 0; l < lists.length; l++) {
        if (!isArr(lists[l])) continue;
        for (i = 0; i < lists[l].length; i++) {
            r = lists[l][i];
            if (!isObj(r)) continue;
            v = isObj(r.video_data) ? r.video_data : (isObj(r.video_detail) ? r.video_detail : null);
            if (v) hgAddSeries(v, out, seen);
            else if (isObj(r.video)) hgAddSeries(r.video, out, seen);
        }
    }
    return out;
}
function onSuggest(st, res) {
    var err = hgApiFailure(st, res, HG_API_HOSTS, issueSuggest);
    if (err) return err;
    var top = parseEnvelope(res.body), data = isObj(top.data) ? top.data : {};
    return ok({ words: suggestWords(data), items: suggestItems(data) });
}
function shortRankIssue(st, hostIdx, metaOnly) {
    var d = st.d, args = st.args;
    var content = trim(txt(args.type)) || 'all';
    var board = trim(txt(args.sub));
    var cur = metaOnly ? { o: 0, s: '', seen: [] } : (st.rankCur || { o: 0, s: '', seen: [] });
    var params = hgDevicePairs(d);
    params.cell_id = '7470092475068071998'; params.tab_type = '26';
    params.selected_items = content;
    if (board) params.sub_selected_items = board;
    if (st.rankPanel) params.panel_selected_items = st.rankPanel;
    params.offset = String(num(cur.o));
    params.limit = '0'; params.client_req_type = '2'; params.client_template = '2';
    params.unlimited_selector_change_type = num(cur.o) > 0 ? '2' : '1';
    if (isArr(cur.seen) && cur.seen.length && content !== 'ranklist_celebrity') params.filter_ids = cur.seen.join(',');
    if (cur.s) params.session_id = cur.s;
    params.user_is_login = '0';
    return hgApiStep(st, metaOnly ? 'x_rank_meta' : 'x_rank', 'GET', HG_PATH_SHORT_RANK, params, null, HG_API_HOSTS, hostIdx);
}
function recRank(raw) {
    if (!raw) return 0;
    var r = raw;
    if (typeof r === 'string') { try { r = JSON.parse(r); } catch (_) { return 0; } }
    if (!isObj(r)) return 0;
    return num(r.rank);
}
function rankParse(data) {
    var view = isObj(data.cell_view) ? data.cell_view : {};
    var sels = view.cell_selector && view.cell_selector.outer_row && isArr(view.cell_selector.outer_row.items) ? view.cell_selector.outer_row.items : [];
    var contents = [], panels = [], i, j, c, boards;
    for (i = 0; i < sels.length; i++) {
        c = sels[i];
        if (!isObj(c)) continue;
        var id = txt(c.selector_item_id);
        boards = [];
        var subItems = c.sub_cell_selector && c.sub_cell_selector.outer_row && isArr(c.sub_cell_selector.outer_row.items) ? c.sub_cell_selector.outer_row.items : [];
        for (j = 0; j < subItems.length; j++) {
            if (!isObj(subItems[j])) continue;
            var subItem = subItems[j];
            boards.push({ id: txt(subItem.selector_item_id), name: txt(subItem.show_name), selected: truthy(subItem.is_selected) });
            if (truthy(subItem.is_selected) && isObj(subItem.panel_selector) && isArr(subItem.panel_selector.inner_rows)) {
                var panelRows = subItem.panel_selector.inner_rows, pr, pi;
                for (pr = 0; pr < panelRows.length; pr++) {
                    if (!isObj(panelRows[pr])) continue;
                    var panelOpts = [], pItems = isArr(panelRows[pr].items) ? panelRows[pr].items : [];
                    for (pi = 0; pi < pItems.length; pi++) {
                        if (!isObj(pItems[pi])) continue;
                        var panelId = txt(pItems[pi].selector_item_id);
                        if (!panelId) continue;
                        panelOpts.push({ id: panelId, label: txt(pItems[pi].show_name), parent: '' });
                    }
                    if (panelOpts.length) {
                        panels.push({
                            key: 'panel_' + panels.length,
                            title: trim(txt(panelRows[pr].row_name)) || '筛选',
                            multi: num(panelRows[pr].selection_type) === 2,
                            options: panelOpts
                        });
                    }
                }
            }
        }
        if (id) contents.push({ id: id, name: txt(c.show_name), selected: truthy(c.is_selected), boards: boards });
    }
    var items = [], cells = isArr(view.cell_data) ? view.cell_data : [];
    for (i = 0; i < cells.length; i++) {
        var cell = cells[i];
        if (!isObj(cell)) continue;
        var vids = isArr(cell.video_data) ? cell.video_data : [];
        for (j = 0; j < vids.length; j++) {
            var v = vids[j];
            if (!isObj(v)) continue;
            var sid = txt(v.series_id) || txt(v.series_id_str), title = trim(txt(v.title) || txt(v.series_title));
            if (!sid || !title) continue;
            var recText = v.rec_text_item && isObj(v.rec_text_item) ? trim(txt(v.rec_text_item.RecommendText)) : '';
            var rawRank = recRank(v.recommend_info);
            var pos = items.length + 1;
            var promoted = recText === '平台推荐';
            var ex = { position: pos, rank: rawRank, source_rank: true };
            if (promoted) ex.promoted = true;
            if (recText) {
                ex.heat = recText;
                ex.score_text = recText;
                var rating = recText.replace(/\s*分$/, '');
                if (/^\d+(?:\.\d+)?$/.test(rating) && floatOf(rating) > 0 && floatOf(rating) <= 10) ex.score = rating;
            }
            if (v.episode_cnt !== undefined) ex.episode_count = num(v.episode_cnt);
            items.push({
                source: SOURCE_ID, id: sid, item_id: sid, type: 'series', title: title,
                cover: jpegCover(txt(v.cover) || txt(v.cover_url)), description: txt(v.intro) || txt(v.video_desc),
                episode_count: num(v.episode_cnt), badges: ['TOP ' + pos], tags: [], extra: ex
            });
        }
        var users = isArr(cell.ugc_user_data) ? cell.ugc_user_data : [];
        for (j = 0; j < users.length; j++) {
            var u = users[j];
            if (!isObj(u)) continue;
            var base = u.user_info && u.user_info.base_info && isObj(u.user_info.base_info) ? u.user_info.base_info : {};
            var actorId = txt(base.actor_id_str) || txt(base.actor_id);
            var uid = txt(u.user_info && u.user_info.user_id) || txt(base.user_id) || actorId;
            var name = trim(txt(base.user_name));
            if (!uid || !name) continue;
            var utext = u.rec_text_item && isObj(u.rec_text_item) ? trim(txt(u.rec_text_item.RecommendText)) : '';
            var intro = trim(txt(u.intro)) || hgFlatTags(u.sub_title_list).join(' · ');
            var uex = { position: items.length + 1, rank: 0, source_rank: true, actor_id: actorId || uid, user_id: uid };
            if (utext) {
                uex.heat = utext;
                uex.score_text = utext;
                var urating = utext.replace(/\s*分$/, '');
                if (/^\d+(?:\.\d+)?$/.test(urating) && floatOf(urating) > 0 && floatOf(urating) <= 10) uex.score = urating;
            }
            if (intro) uex.intro = intro;
            items.push({
                source: SOURCE_ID, id: uid, item_id: uid, type: 'actor', title: name,
                cover: jpegCover(txt(base.user_avatar)), description: intro,
                episode_count: 0, badges: [], tags: hgtmpActorTags(u), extra: uex
            });
        }
    }
    return { contents: contents, panels: panels, items: items, nextOffset: num(data.next_offset), hasMore: truthy(data.has_more), session: txt(data.session_id) };
}
function hgtmpActorTags(u) {
    return hgFlatTags(u.sub_title_list);
}
function rankMetaFrom(contents, data, panels, wantOuter, wantSub) {
    var outer = [], sub = [], i, j, defaults = {};
    for (i = 0; i < contents.length; i++) {
        var c = contents[i];
        outer.push({ id: c.id, label: c.name, parent: '' });
        if (c.selected) defaults.outer = c.id;
        for (j = 0; j < c.boards.length; j++) {
            var b = c.boards[j];
            sub.push({ id: b.id, label: b.name, parent: c.id });
            if (b.selected && (c.selected || !defaults.outer)) { defaults.sub = b.id; }
        }
    }
    if (wantOuter) {
        for (i = 0; i < outer.length; i++) {
            if (outer[i].id === wantOuter) { defaults.outer = wantOuter; break; }
        }
    }
    if (!defaults.outer && outer.length) defaults.outer = outer[0].id;
    if (wantSub) {
        for (i = 0; i < sub.length; i++) {
            if (sub[i].id === wantSub) { defaults.sub = wantSub; break; }
        }
    }
    if (!defaults.sub && sub.length) {
        for (i = 0; i < sub.length; i++) if (sub[i].parent === defaults.outer) { defaults.sub = sub[i].id; break; }
        if (!defaults.sub) defaults.sub = sub[0].id;
    } else if (wantOuter && !wantSub && defaults.sub) {
        var childOk = false;
        for (i = 0; i < sub.length; i++) if (sub[i].id === defaults.sub && sub[i].parent === defaults.outer) { childOk = true; break; }
        if (!childOk) {
            defaults.sub = '';
            for (i = 0; i < sub.length; i++) if (sub[i].parent === defaults.outer) { defaults.sub = sub[i].id; break; }
            if (!defaults.sub) defaults.sub = sub[0].id;
        }
    }
    var groups = [];
    if (outer.length) groups.push({ key: 'outer', title: '分类', multi: false, depends_on: '', options: outer });
    if (sub.length) groups.push({ key: 'sub', title: '榜单', multi: false, depends_on: 'outer', options: sub });
    if (isArr(panels)) {
        for (i = 0; i < panels.length; i++) {
            var pg = panels[i];
            groups.push({ key: pg.key, title: pg.title, multi: !!pg.multi, depends_on: '', options: pg.options });
            defaults[pg.key] = '';
        }
    }
    return { groups: groups, defaults: defaults };
}
function onRank(st, res) {
    var err = hgApiFailure(st, res, HG_API_HOSTS, function (s, h) { return shortRankIssue(s, h, s.op === 'rank_meta'); });
    if (err) return err;
    var top = parseEnvelope(res.body), data = isObj(top.data) ? top.data : {};
    var parsed = rankParse(data);
    if (st.op === 'rank_meta') {
        var rankMeta = rankMetaFrom(parsed.contents, data, parsed.panels, st.rankType, st.rankSub);
        if (st.metaCacheKey) hgMetaCachePut(st.metaCacheKey, rankMeta);
        return ok(rankMeta);
    }
    var seen = isArr(st.rankCur.seen) ? st.rankCur.seen.slice() : [], i;
    for (i = 0; i < parsed.items.length && seen.length < 200; i++) {
        var id = parsed.items[i].id;
        if (id && seen.indexOf(id) < 0) seen.push(id);
    }
    var next = null;
    if (parsed.hasMore && parsed.nextOffset > num(st.rankCur.o) && parsed.items.length) {
        next = { o: parsed.nextOffset, s: parsed.session, seen: seen, c: parsed.items[0] && parsed.contents.length ? '' : '' };
        st.rankCur = { o: parsed.nextOffset, s: parsed.session, seen: seen, pnl: st.rankPanel || '' };
        var content = parsed.contents && parsed.contents.length ? parsed.contents.filter(function (x) { return x.selected; })[0] : null;
        var boardId = '';
        if (content) {
            var selectedBoard = content.boards.filter(function (x) { return x.selected; })[0];
            boardId = selectedBoard ? selectedBoard.id : '';
        }
        st.rankNext = { o: parsed.nextOffset, s: parsed.session, seen: seen, pnl: st.rankPanel || '', c: content ? content.id : (trim(txt(st.args.type)) || 'all'), b: boardId || trim(txt(st.args.sub)) };
    }
    var nextCursor = '';
    if (next) nextCursor = hgEncCursor('s1.', st.rankNext);
    return ok({ items: parsed.items, has_more: !!next, next_cursor: nextCursor, total: 0 });
}
function calendarDate(raw) {
    var s = trim(txt(raw));
    var m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(s);
    if (m) return m[1] + m[2] + m[3];
    return /^\d{8}$/.test(s) ? s : '';
}
function newReleaseIssue(st, hostIdx, calendar) {
    var d = st.d, args = st.args, cur = calendar ? st.calCur : st.newCur;
    var date = calendar ? (calendarDate(args.date) || calendarDate(cur && cur.d)) : '';
    var gender = calendar ? '2' : (trim(txt(args.gender)) || '2');
    var params = hgDevicePairs(d);
    params.order_experiment = 'descend'; params.offset = String(num(cur.o));
    if (date) params.target_date = date;
    params.active_panel = '5'; params.session_id = cur.s || ''; params.version = '0';
    params.gender_type = gender; params.tab_type = '5'; params.filter_type = 'gender';
    params.subscribe_list_opt = '0'; params.tab_style = '2';
    params.need_calendar_schema = 'true'; params.user_is_login = '0';
    return hgApiStep(st, calendar ? 'x_calendar' : 'x_new', 'GET', HG_PATH_NEW_RELEASES, params, null, HG_API_HOSTS, hostIdx);
}
function newReleaseParse(st, data, calendar) {
    var items = [], rows = isArr(data.subscribe_items) ? data.subscribe_items : [], i;
    var cur = calendar ? st.calCur : st.newCur;
    var seen = {}, seenList = isArr(cur && cur.seen) ? cur.seen.slice(0, 120) : [];
    for (i = 0; i < seenList.length; i++) seen[String(seenList[i])] = 1;
    for (i = 0; i < rows.length; i++) {
        var row = rows[i];
        if (!isObj(row)) continue;
        var sub = isObj(row.subscribe_data) ? row.subscribe_data : row;
        var id = txt(sub.series_id) || txt(sub.series_id_str) || txt(row.item_id);
        var title = trim(txt(sub.title) || txt(sub.series_title) || txt(row.name));
        if (!id || id === '0' || !title || seen[id]) continue;
        seen[id] = 1;
        if (seenList.length < 120) seenList.push(id);
        var extra = {};
        if (row.is_online !== undefined) extra.online = truthy(row.is_online);
        if (row.expected_rec_text) extra.expected_text = txt(row.expected_rec_text);
        if (row.sub_info) extra.status_text = txt(row.sub_info);
        var nrStatus = hgApplyStatus(extra, sub, row);
        var when = num(row.schedule_publish_time) || num(row.expected_publish_time);
        if (when) extra.publish_at = when;
        var ctype = row.content_type !== undefined ? num(row.content_type) : (sub.content_type !== undefined ? num(sub.content_type) : 0);
        if (!ctype && txt(row.detail_schema)) {
            var schemaCt = libSchemaParam(txt(row.detail_schema), 'video_content_type');
            if (schemaCt) ctype = num(schemaCt);
        }
        if (ctype) extra.content_type = ctype;
        var tags = hgFlatTags(row.categories || row.rec_tags);
        var heat = txt(row.expected_rec_text);
        if (truthy(row.is_online) && isArr(row.rec_tags) && row.rec_tags[0]) heat = txt(row.rec_tags[0].content);
        if (heat) extra.heat = heat;
        items.push({
            source: SOURCE_ID, id: String(id), item_id: String(id), type: 'series', title: title,
            cover: jpegCover(txt(sub.cover) || txt(row.cover)),
            description: txt(sub.video_desc) || txt(sub.intro) || txt(row.item_desc),
            episode_count: num(sub.episode_cnt) || (isArr(sub.video_list) ? sub.video_list.length : 0),
            badges: (extra.expected_text || nrStatus) ? [txt(extra.expected_text) || nrStatus] : [], tags: tags, extra: extra
        });
    }
    var schema = isObj(data.calendar_schema) ? data.calendar_schema : {};
    var rawDates = isArr(schema.date_list) ? schema.date_list : [], dates = [], di, dv;
    for (di = 0; di < rawDates.length; di++) {
        dv = calendarDate(rawDates[di]);
        if (dv && dates.indexOf(dv) < 0) dates.push(dv);
    }
    var defDate = calendarDate(schema.default_date) || calendarDate(schema.current_date);
    var currentDate = calendarDate(schema.current_date) || defDate;
    var target = calendar ? (calendarDate(st.args.date) || calendarDate(cur && cur.d) || defDate) : '';
    var nextOffset = num(data.next_offset), hasMore = truthy(data.has_more), session = txt(data.session_id);
    var next = null;
    if (hasMore && nextOffset > num(cur.o) && items.length) {
        next = { o: nextOffset, s: session || cur.s || '', seen: seenList };
        if (calendar) next.d = target;
    }
    var nextCursor = next ? hgEncCursor('s1.', next) : '';
    if (next) { if (calendar) st.calCur = next; else st.newCur = next; }
    if (calendar) return { dates: dates, current_date: currentDate, default_date: defDate, target_date: target || defDate, items: items, next: nextCursor, has_more: !!next };
    return { items: items, next_cursor: nextCursor, has_more: !!next, total: items.length };
}
function onNewRelease(st, res) {
    var calendar = st.op === 'calendar';
    var err = hgApiFailure(st, res, HG_API_HOSTS, function (s, h) { return newReleaseIssue(s, h, calendar); });
    if (err) return err;
    var top = parseEnvelope(res.body), data = isObj(top.data) ? top.data : {};
    return ok(newReleaseParse(st, data, calendar));
}
function shortFilterScene(genre, contentType, tag) {
    function sceneOfOne(raw) {
        var value = trim(txt(raw)), low;
        if (!value || value === 'short_play' || value === 'default') return '';
        if (value === 'comic_series' || value === 'ai_series') return value;
        low = value.toLowerCase();
        if (low === 'ai' || low === 'ai_comic' || low === 'ai_series' || low.indexOf('ai_dynamic_comic') >= 0 ||
            low.indexOf('ai_series') >= 0) return 'ai_series';
        if (low === 'comic' || low === 'motion' || low === 'comic_series' || low.indexOf('dynamic_comic') >= 0 ||
            low.indexOf('comic_series') >= 0) return 'comic_series';
        return '';
    }
    function sceneOf(raw) {
        if (isArr(raw)) {
            var i, found;
            for (i = 0; i < raw.length; i++) {
                found = sceneOfOne(raw[i]);
                if (found) return found;
            }
            return '';
        }
        var pieces = trim(txt(raw)).split(','), j, out;
        for (j = 0; j < pieces.length; j++) {
            out = sceneOfOne(pieces[j]);
            if (out) return out;
        }
        return '';
    }
    return sceneOf(contentType) || sceneOf(genre) || sceneOf(tag) || 'default';
}
function categorySelects(args) {
    var p = isObj(args.params) ? args.params : {}, out = {}, map = {
        theme: 'category_dim_theme', role: 'category_dim_role', epoch: 'category_dim_epoch',
        online: 'online_time', online_time: 'online_time', genre: 'genre', gender: 'gender',
        sort: 'sort', creation_status: 'creation_status', category_dim_theme: 'category_dim_theme',
        category_dim_role: 'category_dim_role', category_dim_epoch: 'category_dim_epoch',
        art_style: 'category_dim_art_style', content_type: 'content_type',
        update_status: 'update_status', series_status: 'update_status'
    };
    var keys = ['category_dim_epoch', 'online_time', 'gender', 'category_dim_role', 'genre',
        'creation_status', 'sort', 'category_dim_theme'], i;
    var blocked = { '__proto__': 1, 'constructor': 1, 'prototype': 1, 'hasOwnProperty': 1 };
    var safeKey = /^[A-Za-z][A-Za-z0-9_]{0,63}$/;
    for (i = 0; i < keys.length; i++) out[keys[i]] = [];
    function addValues(target, raw) {
        var vals = [], vi, vv, pieces, pi, pv;
        if (isArr(raw)) {
            for (vi = 0; vi < raw.length; vi++) {
                vv = trim(txt(raw[vi]));
                if (vv && vals.indexOf(vv) < 0) vals.push(vv);
            }
        } else {
            vv = trim(txt(raw));
            if (vv && vv.indexOf(',') >= 0) {
                pieces = vv.split(',');
                for (pi = 0; pi < pieces.length; pi++) {
                    pv = trim(pieces[pi]);
                    if (pv && vals.indexOf(pv) < 0) vals.push(pv);
                }
            } else if (vv) {
                vals.push(vv);
            }
        }
        if (vals.length) out[target] = vals;
    }
    for (var k in p) {
        if (!Object.prototype.hasOwnProperty.call(p, k)) continue;
        if (blocked[k] || k === 'tag') continue;
        var target = map[k] || k;
        if (!map[k] && !safeKey.test(target)) continue;
        if (out[target] === undefined) out[target] = [];
        addValues(target, p[k]);
    }
    var tag = trim(txt(args.tag));
    if (tag && tag !== 'short_play' && tag !== 'comic_series' && tag !== 'ai_series' &&
        (!out.genre || !out.genre.length)) out.genre = [tag];
    return out;
}
function categoryIssue(st, hostIdx, metaOnly) {
    var d = st.d;
    var sel = metaOnly ? null : st.catCur.sel;
    var metaSel = categorySelects(st.args);
    var genreList = (sel && isArr(sel.genre) ? sel.genre : metaSel.genre) || [];
    var ctList = (sel && isArr(sel.content_type) ? sel.content_type : metaSel.content_type) || [];
    var genre = trim(txt(genreList[0])) || trim(txt(st.args.tag));
    var contentType = ctList.join(',') || trim(txt(st.args.content_type));
    var scene = shortFilterScene(genre, contentType, trim(txt(st.args.tag)));
    var body;
    if (metaOnly) {
        body = { req_scene: scene, need_selector_panel: false, req_type: 'only_panel', select_items: metaSel };
        if (genre) body.genre = genre;
        if (contentType) body.content_type = contentType;
        if (trim(txt(st.args.tag))) body.tag = trim(txt(st.args.tag));
    } else {
        var cur = st.catCur;
        body = {
            filter_ids: (cur.seen || []).join(','), req_scene: scene, offset: num(cur.o),
            limit: 18, need_selector_panel: false, select_items: sel,
            session_id: cur.s || '', req_type: 'only_content'
        };
    }
    var params = hgDevicePairs(d);
    return hgApiStep(st, metaOnly ? 'x_category_meta' : 'x_category', 'POST', HG_PATH_SHORT_FILTER, params, body, HG_API_HOSTS, hostIdx);
}
function categoryMetaFrom(data) {
    var rows = isArr(data.selector_rows) ? data.selector_rows : [], out = [], rowKeys = {}, i, j;
    for (i = 0; i < rows.length; i++) {
        if (isObj(rows[i]) && txt(rows[i].type)) rowKeys[txt(rows[i].type)] = 1;
    }
    for (i = 0; i < rows.length; i++) {
        var row = rows[i];
        if (!isObj(row)) continue;
        var key = txt(row.type), name = txt(row.row_name);
        if (!key) continue;
        var opts = [{ id: '', label: /^全部/.test(name) ? name : ('全部' + name), parent: '' }];
        var items = isArr(row.items) ? row.items : [];
        for (j = 0; j < items.length; j++) {
            if (!isObj(items[j])) continue;
            var id = txt(items[j].selector_item_id);
            if (!id) continue;
            opts.push({
                id: id, label: txt(items[j].show_name),
                parent: txt(items[j].parent_id) || txt(items[j].parent_selector_item_id) || txt(items[j].parent)
            });
        }
        var multi = num(row.selection_type) === 2 || num(row.select_type) === 2 ||
            num(row.multi_select) === 1 || row.multi_select === true ||
            key === 'category_dim_theme' || key === 'category_dim_role' || key === 'category_dim_epoch';
        var depends = txt(row.depends_on) || txt(row.depend_on) || txt(row.dependsOn) ||
            txt(row.parent_key) || txt(row.parent_type) || txt(row.parent_row) ||
            txt(row.parent_selector_type);
        if (!depends) {
            var pid = txt(row.parent_id);
            if (pid && rowKeys[pid] && pid !== key) depends = pid;
        }
        var parentId = txt(row.parent_id);
        out.push({
            key: key, title: name, multi: multi, depends_on: depends,
            parent_id: parentId, options: opts
        });
    }
    return out;
}
function onCategory(st, res) {
    var metaOnly = st.stage === 'x_category_meta';
    var err = hgApiFailure(st, res, HG_API_HOSTS, function (s, h) { return categoryIssue(s, h, metaOnly); });
    if (err) return err;
    var top = parseEnvelope(res.body), data = isObj(top.data) ? top.data : {};
    if (metaOnly) {
        var catMeta = { groups: categoryMetaFrom(data) };
        if (st.metaCacheKey) hgMetaCachePut(st.metaCacheKey, catMeta);
        return ok(catMeta);
    }
    var items = hgSeriesList(data.video_data || {});
    var nextOffset = num(data.next_offset), hasMore = truthy(data.has_more), session = txt(data.session_id), cur = st.catCur;
    var seen = (cur.seen || []).slice(), i;
    for (i = 0; i < items.length && seen.length < 200; i++) if (seen.indexOf(items[i].id) < 0) seen.push(items[i].id);
    var next = null;
    if (nextOffset > num(cur.o) && items.length) {
        next = { o: nextOffset, s: session || cur.s || '', seen: seen, sel: cur.sel };
        st.catCur = next;
    }
    return ok({ items: items, has_more: !!next, next_cursor: next ? hgEncCursor('s1.', { o: next.o, s: next.s, seen: next.seen, sel: next.sel }) : '', total: 0 });
}
function planIssue(st, hostIdx, kind) {
    var d = st.d, itemId = st.itemId, params = hgDevicePairs(d);
    params.book_id = itemId;
    if (kind === 'album') params.from = 'single_col_same_ip_series';
    else params.from = 'select_panel_recommend';
    params.scene = '10'; params.session_uuid = st.planSession; params.user_is_login = '0';
    if (kind === 'album') params.filter_ids = itemId;
    return hgApiStep(st, kind === 'album' ? 'x_album' : 'x_related', 'GET', HG_PATH_PLAN, params, null, HG_API_HOSTS, hostIdx);
}
function planItems(st, top) {
    var cells = isArr(top.data) ? top.data : [], out = [], seen = {}, i, j;
    for (i = 0; i < cells.length; i++) {
        var cell = cells[i];
        if (!isObj(cell)) continue;
        if (st.op === 'related' && num(cell.show_type) && num(cell.show_type) !== 160 && num(cell.show_type) !== 401 && num(cell.show_type) !== 547) {
            // still collect from likely related cells; allow 160 first below
        }
        if (st.op === 'related' && num(cell.show_type) === 160) {
            var first = hgSeriesList(cell.video_data || cell.cell_data || {});
            for (j = 0; j < first.length; j++) if (!seen[first[j].id]) { seen[first[j].id] = 1; out.push(first[j]); }
        }
    }
    if (!out.length) {
        for (i = 0; i < cells.length; i++) {
            if (!isObj(cells[i])) continue;
            if (st.op === 'album' && num(cells[i].show_type) && num(cells[i].show_type) !== 547) continue;
            var list = hgSeriesList(cells[i].video_data || cells[i].cell_data || {});
            for (j = 0; j < list.length; j++) if (!seen[list[j].id]) { seen[list[j].id] = 1; out.push(list[j]); }
        }
    }
    return out;
}
function onPlan(st, res) {
    var kind = st.op === 'album' ? 'album' : 'related';
    var err = hgApiFailure(st, res, HG_API_HOSTS, function (s, h) { return planIssue(s, h, kind); });
    if (err) return err;
    var top = parseEnvelope(res.body);
    return ok({ items: planItems(st, top), has_more: false, next_cursor: '', total: 0 });
}

function hotSearchIssue(st, hostIdx) {
    var d = st.d, params = hgDevicePairs(d);
    params.user_is_login = '0'; params.bookstore_tab = '16'; params.bookstore_tab_type = '16';
    params.scene = '10'; params.limit = '0'; params.tab_name = 'feed';
    params.from = 'search_input_page'; params.query_history_removed = 'false'; params.offset = '0';
    params.search_middle_page_version = '4'; params.search_source = '1';
    params.new_search_middle_page = 'true'; params.hot_word_exchange = 'false';
    return hgApiStep(st, 'x_hot_search', 'GET', HG_PATH_PLAN, params, null, HG_API_HOSTS, hostIdx);
}
function hotTopicWord(url) {
    var m = /[?&]directQueryWord=([^&]+)/.exec(String(url || ''));
    if (!m) return '';
    try { return trim(decodeURIComponent(String(m[1]).replace(/\+/g, ' '))); } catch (_) { return ''; }
}
function hotSearchParse(data) {
    var cells = isArr(data) ? data : (isObj(data) && isArr(data.cells) ? data.cells : []);
    var guesses = [], boards = [], seenGuess = {};
    function addItem(list, seen, row, asGuess) {
        if (!isObj(row)) return;
        var word = trim(txt(row.title) || txt(row.word) || txt(row.query));
        if (!word) return;
        var key = word;
        if (seen && seen[key]) return;
        if (seen) seen[key] = 1;
        var score = trim(txt(row.card_tips) || txt(row.rec_text) || txt(row.search_score) ||
            txt(row.heat) || (isObj(row.tag_info) ? txt(row.tag_info.text) : ''));
        var item = { word: word, series_id: txt(row.series_id) || txt(row.series_id_str), score: score };
        var sid = item.series_id;
        if (sid) {
            item.cover = jpegCover(txt(row.cover));
            item.episode_count = num(row.episode_cnt);
            item.content_type = num(row.content_type);
        }
        if (list) list.push(item);
    }
    function parseCells(list, board, forGuesses) {
        for (var i = 0; i < list.length; i++) {
            var cell = list[i];
            if (!isObj(cell)) continue;
            if (cell.lynx_data !== undefined && cell.lynx_data !== null) {
                var lynx = cell.lynx_data;
                if (typeof lynx === 'string') { try { lynx = JSON.parse(lynx); } catch (_) { lynx = null; } }
                if (isArr(lynx)) parseCells(lynx, board, forGuesses);
            }
            var rows = isArr(cell.video_data) ? cell.video_data : [];
            var seen = board ? board._seen : (forGuesses ? seenGuess : null);
            for (var j = 0; j < rows.length; j++) {
                addItem(board ? board.items : (forGuesses ? guesses : null), seen, rows[j], forGuesses);
            }
            var topics = isArr(cell.video_topic) ? cell.video_topic : [];
            for (var k = 0; k < topics.length; k++) {
                var tp = topics[k];
                if (!isObj(tp)) continue;
                var tw = trim(txt(tp.title)) || hotTopicWord(tp.url);
                if (!tw) continue;
                var info = isArr(tp.secondary_info_list) && isObj(tp.secondary_info_list[0]) ? tp.secondary_info_list[0] : {};
                var tit = { word: tw, series_id: '', score: trim(txt(info.content) || txt(tp.heat)) };
                var target = board ? board.items : (forGuesses ? guesses : null);
                var tseen = board ? board._seen : (forGuesses ? seenGuess : null);
                if (!target || (tseen && tseen[tw])) continue;
                if (tseen) tseen[tw] = 1;
                target.push(tit);
            }
            var nested = isArr(cell.cell_data) ? cell.cell_data : [];
            for (var b = 0; b < nested.length; b++) {
                var rawBoard = nested[b];
                if (typeof rawBoard === 'string') { try { rawBoard = JSON.parse(rawBoard); } catch (_) { rawBoard = null; } }
                if (!isObj(rawBoard)) continue;
                var nb = { name: trim(txt(rawBoard.cell_name)) || '热搜榜', items: [] };
                nb._seen = {};
                parseCells([rawBoard], nb, false);
                if (nb.items.length) {
                    delete nb._seen;
                    boards.push(nb);
                }
            }
        }
    }
    parseCells(cells, null, true);
    return { guesses: guesses, boards: boards };
}
function onHotSearch(st, res) {
    var err = hgApiFailure(st, res, HG_API_HOSTS, function (s, h) { return hotSearchIssue(s, h); });
    if (err) return err;
    var top = parseEnvelope(res.body);
    var hotOut = hotSearchParse(top.data);
    if (st.metaCacheKey) hgMetaCachePut(st.metaCacheKey, hotOut);
    return ok(hotOut);
}
function personIssue(st, hostIdx) {
    var params = hgDevicePairs(st.d);
    params.user_id = st.userId; params.user_is_login = '0';
    return hgApiStep(st, 'x_person', 'GET', HG_PATH_PROFILE, params, null, HG_API_HOSTS, hostIdx);
}
function onPerson(st, res) {
    var err = hgApiFailure(st, res, HG_API_HOSTS, function (s, h) { return personIssue(s, h); });
    if (err) return err;
    var top = parseEnvelope(res.body), data = isObj(top.data) ? top.data : {};
    var u = isObj(data.ugc_user) ? data.ugc_user : (isObj(data.user) ? data.user : {});
    var base = isObj(u.base_info) ? u.base_info : u;
    var tag = isObj(u.user_tag) ? u.user_tag : {};
    var expand = isObj(u.user_expand) ? u.user_expand : {};
    var relation = isObj(u.user_relation) ? u.user_relation : {};
    var name = trim(txt(base.user_name) || txt(u.user_name) || txt(u.name));
    if (!name) return fail('not_found', 'person not found');
    return ok({
        user_id: txt(u.user_id) || txt(data.user_id) || st.userId,
        name: name,
        avatar: txt(base.user_avatar) || txt(u.user_avatar) || txt(u.avatar),
        description: trim(txt(base.description) || txt(u.description) || txt(u.signature)),
        tags: hgFlatTags(tag.sub_title_list),
        labels: hgFlatTags(expand.sub_title_list),
        followers: num(relation.fans_num) || num(u.fans_num),
        likes: num(relation.recv_digged_count) || num(u.recv_digged_count)
    });
}
function personWorksIssue(st, hostIdx) {
    var path = HG_PATH_USER_PROFILE + encodeURIComponent(st.userId) + '/v1';
    var params = hgDevicePairs(st.d), body;
    if (st.personCur.t < 0) {
        body = {
            aid: 8662, comment_source: 1506, extra_param: { enter_source: '12' },
            locate_album_id: '', sort: 'time_desc', target_user_id: st.userId
        };
        return hgApiStep(st, 'x_person_tabs', 'POST', path, params, body, HG_API_HOSTS, hostIdx);
    }
    body = {
        comment_source: 1506, count: 18, cursor: st.personCur.c || '',
        extra_param: { is_video_tab_comment: '1' }, locate_post_id: '',
        profile_user_type: 0, sort: 'time_desc', sub_tab_type: st.personCur.s,
        tab_type: st.personCur.t, target_user_id: st.userId
    };
    return hgApiStep(st, 'x_person_works', 'POST', path, params, body, HG_API_HOSTS, hostIdx);
}
function onPersonTabs(st, res) {
    var err = hgApiFailure(st, res, HG_API_HOSTS, function (s, h) { return personWorksIssue(s, h); });
    if (err) return err;
    var top = parseEnvelope(res.body), data = isObj(top.data) ? top.data : {};
    var tabs = isArr(data.tabs) ? data.tabs : (isObj(data.hightlight) ? [data.hightlight] : []);
    var chosen = null, i, j;
    for (i = 0; i < tabs.length && !chosen; i++) {
        if (!isObj(tabs[i])) continue;
        var subs = isArr(tabs[i].sub_tabs) ? tabs[i].sub_tabs : [];
        for (j = 0; j < subs.length; j++) {
            if (isObj(subs[j]) && trim(txt(subs[j].name)) === '剧作') {
                chosen = { t: num(tabs[i].tab_type), s: num(subs[j].tab_type) };
                break;
            }
        }
    }
    if (!chosen) {
        for (i = 0; i < tabs.length && !chosen; i++) {
            if (!isObj(tabs[i]) || trim(txt(tabs[i].name)) !== '剧作') continue;
            var list = isArr(tabs[i].sub_tabs) ? tabs[i].sub_tabs : [];
            if (!list.length) continue;
            var pick = list[0];
            for (j = 0; j < list.length; j++) if (isObj(list[j]) && trim(txt(list[j].name)) === '全部') { pick = list[j]; break; }
            chosen = { t: num(tabs[i].tab_type), s: num(pick.tab_type) };
        }
    }
    if (!chosen || !chosen.t) return ok({ items: [], next_cursor: '', has_more: false, total: 0 });
    st.personCur = { c: '', t: chosen.t, s: chosen.s };
    return personWorksIssue(st, 0);
}
function onPersonWorks(st, res) {
    var err = hgApiFailure(st, res, HG_API_HOSTS, function (s, h) { return personWorksIssue(s, h); });
    if (err) return err;
    var top = parseEnvelope(res.body), data = isObj(top.data) ? top.data : {};
    var rows = isArr(data.data_list) ? data.data_list : [];
    var items = [], seen = {}, i;
    for (i = 0; i < rows.length && items.length < 100; i++) {
        var row = rows[i];
        if (!isObj(row) || !isObj(row.video)) continue;
        var v = row.video, common = isObj(v.common) ? v.common : {};
        var sid = txt(v.video_id) || txt(v.series_id), title = trim(txt(common.title));
        if (!sid || !title || seen[sid]) continue;
        seen[sid] = 1;
        var stat = isObj(v.stat) ? v.stat : {}, expand = isObj(v.expand) ? v.expand : {};
        var ex = {};
        if (stat.hot !== undefined) ex.hot_score = num(stat.hot);
        if (stat.play_cnt !== undefined) ex.play_count = num(stat.play_cnt);
        if (v.expand && v.expand.episode_cnt !== undefined) ex.episode_count = num(v.expand.episode_cnt);
        items.push({
            source: SOURCE_ID, id: sid, item_id: sid, type: 'series', title: title,
            cover: jpegCover(txt(common.cover)), description: txt(common.intro),
            episode_count: num(expand.episode_cnt), badges: [],
            tags: hgFlatTags(expand.sub_title_list), extra: ex
        });
    }
    var info = isObj(data.common_list_info) ? data.common_list_info : {};
    var hasMore = truthy(info.has_more), nextCur = txt(info.cursor);
    var next = '';
    if (hasMore && nextCur && items.length) {
        next = hgEncCursor('p1.', { u: st.userId, c: nextCur, t: st.personCur.t, s: st.personCur.s });
    }
    return ok({ items: items, next_cursor: next, has_more: next !== '', total: 0 });
}


/* ---------------------------------------------------------------- related works */
function rwNormNovel(raw) {
    if (!isObj(raw)) return null;
    var id = txt(raw.book_id) || txt(raw.book_id_str);
    var title = trim(txt(raw.title) || txt(raw.book_name));
    var shortTitle = trim(txt(raw.short_title) || txt(raw.book_short_name));
    if (!id && !title && !shortTitle) return null;
    var out = { book_id: id, title: title, short_title: shortTitle };
    if (raw.status !== undefined) out.status = num(raw.status);
    var tags = hgFlatTags(raw.tags);
    if (tags.length) out.tags = tags;
    if (raw.reads !== undefined) out.reads = num(raw.reads);
    var cover = txt(raw.cover_url) || txt(raw.thumb_url) || txt(raw.cover);
    if (cover) out.cover_url = cover;
    return out;
}
function rwCoreTitle(raw) {
    var t = trim(txt(raw));
    if (!t) return '';
    t = t.replace(/^[《》"'“”‘’]+|[《》"'“”‘’]+$/g, '');
    for (var n = 0; n < 8; n++) {
        var prev = t;
        t = trim(t.replace(/[\(（\[【][^\)）\]】]{1,20}[\)）\]】]/g, ''));
        t = trim(t.replace(/\s*(第\s*[0-9一二三四五六七八九十百]+\s*[季部期]|[0-9]+)\s*$/, ''));
        t = trim(t.replace(/\s*(短剧版|漫剧版|动态漫版|动漫版|真人版|新版|旧版|完整版|精编版|特别篇|番外篇?)\s*$/, ''));
        t = trim(t.replace(/^[《》"'“”‘’\-:：·— ]+|[《》"'“”‘’\-:：·— ]+$/g, ''));
        if (t === prev) break;
    }
    return t;
}
function rwNormTitleKey(raw) {
    var core = rwCoreTitle(raw), out = '', i, c;
    for (i = 0; i < core.length; i++) {
        c = core.charCodeAt(i);
        if ((c >= 48 && c <= 57) || (c >= 65 && c <= 90) || (c >= 97 && c <= 122) ||
            (c >= 0x3400 && c <= 0x9fff) || (c >= 0xff10 && c <= 0xff19) ||
            (c >= 0xff21 && c <= 0xff3a) || (c >= 0xff41 && c <= 0xff5a)) {
            out += core.charAt(i).toLowerCase();
        }
    }
    return out;
}
function rwSameWork(candTitle, wantKeys) {
    var ck = rwNormTitleKey(candTitle);
    if (!ck) return false;
    for (var i = 0; i < wantKeys.length; i++) {
        var wk = wantKeys[i];
        if (!wk) continue;
        if (ck === wk) return true;
        if (Math.min(ck.length, wk.length) >= 3 && (ck.indexOf(wk) >= 0 || wk.indexOf(ck) >= 0)) return true;
    }
    return false;
}
function rwHasComicKeyword(raw) {
    var s = trim(txt(raw)).toLowerCase();
    if (!s) return false;
    var kw = ['漫剧', '动态漫', '动漫', '动画', 'ai剧', 'ai漫'];
    for (var i = 0; i < kw.length; i++) if (s.indexOf(kw[i]) >= 0) return true;
    return false;
}
function rwIsComicItem(item, novel) {
    if (!isObj(item)) return false;
    if (item.extra && num(item.extra.content_type) === 1004) return true;
    if (rwHasComicKeyword(item.category) || rwHasComicKeyword(item.title)) return true;
    var tags = isArr(item.tags) ? item.tags : [], i;
    for (i = 0; i < tags.length; i++) if (rwHasComicKeyword(tags[i])) return true;
    if (novel && isArr(novel.tags)) for (i = 0; i < novel.tags.length; i++) if (rwHasComicKeyword(novel.tags[i])) return true;
    return false;
}
function rwComicGenre(item, novel) {
    var tags = isArr(item.tags) ? item.tags : [], i, t;
    t = trim(txt(item.category));
    if (t && !rwHasComicKeyword(t)) return t;
    for (i = 0; i < tags.length; i++) {
        t = trim(txt(tags[i]));
        if (t && !rwHasComicKeyword(t)) return t;
    }
    if (novel && isArr(novel.tags)) for (i = 0; i < novel.tags.length; i++) {
        t = trim(txt(novel.tags[i]));
        if (t && !rwHasComicKeyword(t)) return t;
    }
    return '';
}
function rwMergeItem(base, detail) {
    if (!isObj(detail)) return base;
    var out = {}, k;
    for (k in base) if (Object.prototype.hasOwnProperty.call(base, k)) out[k] = base[k];
    if (detail.title) out.title = detail.title;
    // Hydration fills a missing cover only. Batch detail responses may fall
    // back to an episode cover, which must not replace the series poster
    // already resolved for album/search rows.
    if (detail.cover && !out.cover) out.cover = detail.cover;
    if (detail.description) out.description = detail.description;
    if (detail.episode_count) out.episode_count = detail.episode_count;
    if (isArr(detail.tags) && detail.tags.length) out.tags = detail.tags;
    if (isObj(detail.extra)) {
        var ex = isObj(out.extra) ? out.extra : {}, ek;
        for (ek in detail.extra) if (Object.prototype.hasOwnProperty.call(detail.extra, ek)) ex[ek] = detail.extra[ek];
        out.extra = ex;
    }
    return out;
}
var HG_META_CACHE = {}, HG_META_CACHE_ORDER = [], HG_META_CACHE_TTL = 600000;
function hgMetaCacheGet(key) {
    var entry = HG_META_CACHE[key];
    if (!entry) return null;
    if ((new Date()).getTime() - entry.at > HG_META_CACHE_TTL) {
        delete HG_META_CACHE[key];
        var oi = HG_META_CACHE_ORDER.indexOf(key);
        if (oi >= 0) HG_META_CACHE_ORDER.splice(oi, 1);
        return null;
    }
    return entry.data;
}
function hgMetaCachePut(key, data) {
    if (!key) return;
    var oi = HG_META_CACHE_ORDER.indexOf(key);
    if (oi >= 0) HG_META_CACHE_ORDER.splice(oi, 1);
    HG_META_CACHE_ORDER.push(key);
    HG_META_CACHE[key] = { at: (new Date()).getTime(), data: data };
    while (HG_META_CACHE_ORDER.length > 32) {
        var old = HG_META_CACHE_ORDER.shift();
        if (old !== key) delete HG_META_CACHE[old];
    }
}
function hgParamsKey(obj) {
    if (!isObj(obj)) return '';
    var keys = [], k, sorted = {};
    for (k in obj) if (Object.prototype.hasOwnProperty.call(obj, k)) keys.push(k);
    keys.sort();
    for (var i = 0; i < keys.length; i++) sorted[keys[i]] = obj[keys[i]];
    return JSON.stringify(sorted);
}
function hgMetaKey(st) {
    var a = st.args || {}, auth = hgCloudAuthKey(st);
    if (st.op === 'rank_meta') {
        return 'rm|' + JSON.stringify([trim(txt(a.type)), trim(txt(a.sub)), trim(txt(a.panel))]) + '|' + auth;
    }
    if (st.op === 'category_meta') {
        return 'cm|' + JSON.stringify([trim(txt(a.tag)), hgParamsKey(a.params), trim(txt(a.content_type))]) + '|' + auth;
    }
    return '';
}
var HG_RW_CACHE = {}, HG_RW_CACHE_ORDER = [], HG_RW_CACHE_TTL = 300000;
function hgRwCacheGet(key) {
    var entry = HG_RW_CACHE[key];
    if (!entry) return null;
    if ((new Date()).getTime() - entry.at > HG_RW_CACHE_TTL) {
        delete HG_RW_CACHE[key];
        var oi = HG_RW_CACHE_ORDER.indexOf(key);
        if (oi >= 0) HG_RW_CACHE_ORDER.splice(oi, 1);
        return null;
    }
    return entry.data;
}
function hgRwCachePut(key, data) {
    if (!key) return;
    var oi = HG_RW_CACHE_ORDER.indexOf(key);
    if (oi >= 0) HG_RW_CACHE_ORDER.splice(oi, 1);
    HG_RW_CACHE_ORDER.push(key);
    HG_RW_CACHE[key] = { at: (new Date()).getTime(), data: data };
    while (HG_RW_CACHE_ORDER.length > 16) {
        var old = HG_RW_CACHE_ORDER.shift();
        if (old !== key) delete HG_RW_CACHE[old];
    }
}
function rwCacheKey(itemId, cur, novel, auth) {
    var nid = novel ? trim(txt(novel.book_id || novel.book_id_str)) : '';
    var tags = cur && isArr(cur.tags) ? cur.tags.slice().sort() : [];
    var payload = {
        id: txt(itemId),
        title: trim(txt(cur && cur.title)).slice(0, 128),
        category: trim(txt(cur && cur.category)).slice(0, 64),
        cover: txt(cur && cur.cover),
        description: trim(txt(cur && cur.description)).slice(0, 256),
        ct: num(cur && cur.extra && cur.extra.content_type),
        novel: nid,
        tags: tags,
        auth: auth || ''
    };
    return hex(md5(utf8(JSON.stringify(payload))));
}
function rwSetCacheKey(st) {
    var rw = st.rw;
    if (!rw) return '';
    rw.cacheKey = rwCacheKey(st.itemId, rw.current, rw.novel, hgCloudAuthKey(st));
    return rw.cacheKey;
}
function rwPrepareKeys(st) {
    var rw = st.rw, cur = rw.current, novel = rw.novel;
    var titleCore = rwCoreTitle(cur.title);
    var keys = [], novelKeys = [], i, nt, nc, nk, tk;
    if (novel) {
        nt = [novel.short_title, novel.title];
        for (i = 0; i < nt.length; i++) {
            nc = rwCoreTitle(nt[i]);
            if (nc.length >= 2) {
                if (!rw.searchQuery) rw.searchQuery = nc;
                nk = rwNormTitleKey(nc);
                if (nk && keys.indexOf(nk) < 0) keys.push(nk);
                if (nk && novelKeys.indexOf(nk) < 0) novelKeys.push(nk);
            }
        }
    }
    if (titleCore.length >= 2) {
        if (!rw.searchQuery) rw.searchQuery = titleCore;
        tk = rwNormTitleKey(titleCore);
        if (tk && keys.indexOf(tk) < 0) keys.push(tk);
    }
    rw.matchKeys = keys;
    rw.novelKeys = novelKeys;
    rw.comicQuery = rwComicGenre(cur, novel);
    rw.isComic = rwIsComicItem(cur, novel);
}
function rwFastAddRequest(st, reqs, stages, hosts, stage, step) {
    if (!step || step.type !== 'http') return false;
    reqs.push(step.request);
    stages.push(stage);
    hosts.push(0);
    return true;
}
function rwFastIssue(st, reqs, stages, hosts, phase) {
    var rw = st.rw;
    rw.fastStages = stages;
    rw.fastHosts = hosts;
    rw.fastPhase = phase;
    st.stage = 'x_rw_parallel';
    st.hostIdx = 0;
    return { type: 'parallel', requests: reqs, state: st };
}
function rwFastStart(st) {
    rwPrepareKeys(st);
    var reqs = [], stages = [], hosts = [], rw = st.rw;
    rwFastAddRequest(st, reqs, stages, hosts, 'x_rw_album', rwAlbumIssue(st, 0));
    rwFastAddRequest(st, reqs, stages, hosts, 'x_rw_rec', rwRecIssue(st, 0));
    if (rw.searchQuery) rwFastAddRequest(st, reqs, stages, hosts, 'x_rw_search', rwTitleSearchIssue(st, 0));
    if (rw.comicQuery) rwFastAddRequest(st, reqs, stages, hosts, 'x_rw_comic_search', rwComicSearchIssue(st, 0));
    if (!rw.isComic && (rw.comicQuery || rw.searchQuery)) rwFastAddRequest(st, reqs, stages, hosts, 'x_rw_rel_search', rwRelSearchIssue(st, 0));
    if (rw.isComic) rwFastAddRequest(st, reqs, stages, hosts, 'x_rw_discover', rwDiscoverIssue(st, 0));
    if (!reqs.length) return rwFinalize(st);
    return rwFastIssue(st, reqs, stages, hosts, 'data');
}
function rwFastPlanResponse(host, res, mode) {
    var hosts = HG_API_HOSTS, max = hosts.length;
    function canRetry() { return host + 1 < max; }
    if (!res || (res.status !== 200 && res.status !== 0)) return { retry: canRetry(), top: null };
    var top = parseEnvelope(res.body);
    if (!top) return { retry: canRetry(), top: null };
    var code = envCode(top);
    if (code !== 0) {
        if (code === '110001' && canRetry()) return { retry: true, top: null };
        return { retry: false, top: null };
    }
    return { retry: false, top: top };
}
function rwFastSearchResponse(host, res) {
    var hosts = HG_READ_HOSTS, max = hosts.length, top = null;
    var transport = !res || (res.status !== 200 && res.status !== 0);
    if (!transport) {
        top = parseEnvelope(res.body);
        if (top) {
            var code = envCode(top);
            if (code !== 0) {
                if (code === '110001' && host + 1 < max) return { retry: true, items: [] };
                // Valid envelope business error (not 110001): never retry it on
                // every host or disguise it as an empty successful page.
                return { retry: false, items: [] };
            }
        }
    }
    if (!top && (transport || (res && (res.status === 200 || res.status === 0))) && host + 1 < max) {
        return { retry: true, items: [] };
    }
    return { retry: false, items: top ? rwParseSearch(top) : [] };
}
function rwFastDiscoverParse(res) {
    if (!res || (res.status !== 200 && res.status !== 0)) return [];
    var top = parseEnvelope(res.body);
    if (!top || envCode(top) !== 0) return [];
    var data = isObj(top.data) ? top.data : {};
    var tabs = isArr(data.tab_item) ? data.tab_item : [], chosen = null, i;
    for (i = 0; i < tabs.length; i++) if (isObj(tabs[i]) && num(tabs[i].tab_type) === 36) { chosen = tabs[i]; break; }
    if (!chosen) for (i = 0; i < tabs.length; i++) if (isObj(tabs[i]) && isArr(tabs[i].cell_data)) { chosen = tabs[i]; break; }
    return chosen ? hgSeriesList(chosen.cell_data || {}) : [];
}
function rwFastStageStep(st, stage, host) {
    if (stage === 'x_rw_album') return rwAlbumIssue(st, host);
    if (stage === 'x_rw_rec') return rwRecIssue(st, host);
    if (stage === 'x_rw_search') return rwTitleSearchIssue(st, host);
    if (stage === 'x_rw_comic_search') return rwComicSearchIssue(st, host);
    if (stage === 'x_rw_rel_search') return rwRelSearchIssue(st, host);
    if (stage === 'x_rw_discover') return rwDiscoverIssue(st, host);
    return null;
}
function rwHydrateStep(st, batch, hostIdx) {
    st.rw.hyBatch = batch;
    return hgApiStep(st, 'x_rw_hydrate', 'POST', HG_PATH_SERIES_BATCH, hgDevicePairs(st.d), {
        series_id: batch.join(','),
        dr_scene: 'player',
        biz_param: {
            detail_page_version: 0, need_all_video_definition: false, need_mp4_align: false,
            source: 7, use_os_player: false, use_server_dns: false
        }
    }, HG_API_HOSTS, hostIdx);
}
function rwFastHydrateIssue(st, batches, hosts) {
    var reqs = [], stages = [], hs = [], i;
    for (i = 0; i < batches.length; i++) {
        var host = hosts ? hosts[i] : 0;
        var step = rwHydrateStep(st, batches[i], host);
        if (step && step.type === 'http') {
            reqs.push(step.request);
            stages.push('x_rw_hydrate');
            hs.push(host);
        }
    }
    if (!reqs.length) return rwFinalize(st);
    return rwFastIssue(st, reqs, stages, hs, 'hydrate');
}
function rwFastHydrateStart(st) {
    var rw = st.rw;
    if (!rw.hyStarted) rwCopyHydrateIds(st);
    if (!rw.hyIds.length) {
        rw.hydrateDone = true;
        return rwFinalize(st);
    }
    var batches = [], i, count = 0, start = rw.hyIdx || 0;
    for (i = start; i < rw.hyIds.length && batches.length < 4; i += 10) {
        var batch = rw.hyIds.slice(i, i + 10);
        batches.push(batch);
        count += batch.length;
    }
    if (!batches.length) {
        rw.hydrateDone = true;
        return rwFinalize(st);
    }
    rw.fastHydrateBatches = batches;
    rw.fastRoundCount = count;
    return rwFastHydrateIssue(st, batches, null);
}
function rwFastAfterData(st) {
    var rw = st.rw;
    if (!rw.albumItems.length && !rw.albumFallbackTried) {
        var albumId = trim(txt(rw.current && rw.current.extra && rw.current.extra.album_id));
        if (albumId && albumId !== '0') {
            rw.albumFallbackTried = true;
            rw.albumFallbackId = albumId;
            rw.fastPhase = 'after_album_detail';
            return rwAlbumDetailIssue(st, 0);
        }
    }
    return rwFastHydrateStart(st);
}
function onRwParallel(st, res) {
    var rw = st.rw, responses = isObj(res) && isArr(res.responses) ? res.responses : null;
    var stages = rw && isArr(rw.fastStages) ? rw.fastStages : [];
    var hosts = rw && isArr(rw.fastHosts) ? rw.fastHosts : [];
    if (!responses || responses.length !== stages.length) return fail('upstream', 'invalid parallel response');
    var retryReqs = [], retryStages = [], retryHosts = [], i, stage, host, out, retry, resOne;
    if (rw.fastPhase === 'hydrate') {
        var batches = isArr(rw.fastHydrateBatches) ? rw.fastHydrateBatches : [];
        var nextBatches = [], nextHosts = [], reqsH = [], stagesH = [], hostsH = [];
        for (i = 0; i < stages.length; i++) {
            resOne = responses[i]; host = hosts[i] || 0;
            retry = false;
            if (resOne && (resOne.status === 200 || resOne.status === 0)) {
                var topH = parseEnvelope(resOne.body);
                if (topH && envCode(topH) === 0) rwHydrateParse(st, resOne);
                else if (topH && envCode(topH) === '110001' && host + 1 < HG_API_HOSTS.length) retry = true;
            } else if (host + 1 < HG_API_HOSTS.length) retry = true;
            if (retry && batches[i]) {
                var stepH = rwHydrateStep(st, batches[i], host + 1);
                if (stepH && stepH.type === 'http') {
                    nextBatches.push(batches[i]);
                    nextHosts.push(host + 1);
                    reqsH.push(stepH.request);
                    stagesH.push('x_rw_hydrate');
                    hostsH.push(host + 1);
                }
            }
        }
        if (reqsH.length) {
            rw.fastHydrateBatches = nextBatches;
            return rwFastIssue(st, reqsH, stagesH, hostsH, 'hydrate');
        }
        rw.hyIdx = (rw.hyIdx || 0) + (rw.fastRoundCount || 0);
        rw.fastRoundCount = 0;
        if (rw.hyIdx < rw.hyIds.length) return rwFastHydrateStart(st);
        rw.hydrateDone = true;
        return rwFinalize(st);
    }
    for (i = 0; i < stages.length; i++) {
        stage = stages[i]; host = hosts[i] || 0; resOne = responses[i]; retry = false;
        if (stage === 'x_rw_album') {
            out = rwFastPlanResponse(host, resOne, 'album');
            if (out.retry) retry = true;
            else st.rw.albumItems = out.top ? rwPlanItems(out.top, 'album').items : [];
        } else if (stage === 'x_rw_rec') {
            out = rwFastPlanResponse(host, resOne, 'related');
            if (out.retry) retry = true;
            else {
                var parsedRec = out.top ? rwPlanItems(out.top, 'related') : { items: [], generic: true };
                st.rw.recItems = parsedRec.items;
                st.rw.recGeneric = parsedRec.generic;
            }
        } else if (stage === 'x_rw_search') {
            out = rwFastSearchResponse(host, resOne);
            if (out.retry) retry = true;
            else { st.rw.searchHits = out.items; st.rw.searchDone = true; }
        } else if (stage === 'x_rw_comic_search') {
            out = rwFastSearchResponse(host, resOne);
            if (out.retry) retry = true;
            else { st.rw.comicHits = out.items; st.rw.comicSearchDone = true; }
        } else if (stage === 'x_rw_rel_search') {
            out = rwFastSearchResponse(host, resOne);
            if (out.retry) retry = true;
            else { st.rw.relHits = out.items; st.rw.relSearchDone = true; }
        } else if (stage === 'x_rw_discover') {
            st.rw.discoverItems = rwFastDiscoverParse(resOne);
            st.rw.discoverDone = true;
        }
        if (retry) {
            var retryStep = rwFastStageStep(st, stage, host + 1);
            if (retryStep && retryStep.type === 'http') {
                retryReqs.push(retryStep.request);
                retryStages.push(stage);
                retryHosts.push(host + 1);
            }
        }
    }
    if (retryReqs.length) return rwFastIssue(st, retryReqs, retryStages, retryHosts, 'data');
    return rwFastAfterData(st);
}
function rwNextAfterDetail(st) {
    if (st.rw && st.rw.fast) return st.rw.albumItems.length || st.rw.fastPhase === 'after_album_detail' ? rwFastAfterData(st) : rwFastStart(st);
    return rwAlbumIssue(st, 0);
}
function rwDetailIssue(st, hostIdx) {
    var p = hgBaseParams(st.d);
    p._rticket = String((new Date()).getTime());
    p.video_series_id = st.itemId; p.vs_id_type = '1';
    return signedStep(st, HG_PATH_DETAIL_V2, p, HG_READ_HOSTS, hostIdx, 'x_rw_detail', HG_PROFILE_LEGACY);
}
function rwDetailRetry(st, res) {
    if (res.status !== 200 && res.status !== 0) {
        if ((st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) return rwDetailIssue(st, (st.hostIdx || 0) + 1);
        return rwNextAfterDetail(st);
    }
    var top = parseEnvelope(res.body);
    if (!top) {
        if ((st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) return rwDetailIssue(st, (st.hostIdx || 0) + 1);
        return rwNextAfterDetail(st);
    }
    var code = envCode(top);
    if (code !== 0) {
        if (code === '110001' && (st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) return rwDetailIssue(st, (st.hostIdx || 0) + 1);
        return rwNextAfterDetail(st);
    }
    var data = isObj(top.data) ? top.data : {}, video = isObj(data.video_data) ? data.video_data : null;
    if (!video) {
        if (!st.rwDetailLegacy) { st.rwDetailLegacy = true; return rwDetailIssueLegacy(st, 0); }
        return rwNextAfterDetail(st);
    }
    var item = toDetailItem(video, st.itemId);
    st.rw.current = item;
    st.rw.current.extra.content_type = num(video.content_type) || num(item.extra && item.extra.content_type) || 0;
    if (!st.rw.novel && txt(video.related_novel_book_id)) st.rw.novel = { book_id: txt(video.related_novel_book_id) };
    if (isObj(video.video_relate_book) || isObj(data.video_relate_book)) {
        var rb = isObj(video.video_relate_book) ? video.video_relate_book : data.video_relate_book;
        var book = isObj(rb.book_info) ? rb.book_info : rb;
        var novel = rwNormNovel(book);
        if (novel) st.rw.novel = novel;
    }
    rwSetCacheKey(st);
    return rwNextAfterDetail(st);
}
function rwDetailIssueLegacy(st, hostIdx) {
    var p = hgBaseParams(st.d);
    p._rticket = String((new Date()).getTime());
    p.series_id = st.itemId;
    return signedStep(st, HG_PATH_DETAIL_V1, p, HG_READ_HOSTS, hostIdx, 'x_rw_detail', HG_PROFILE_LEGACY);
}
function onRwDetail(st, res) {
    if (st.rwDetailLegacy) {
        if (res.status !== 200 && res.status !== 0) {
            if ((st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) return rwDetailIssueLegacy(st, (st.hostIdx || 0) + 1);
            return rwNextAfterDetail(st);
        }
        var topL = parseEnvelope(res.body);
        var videoL = topL && isObj(topL.data) && isObj(topL.data.video_data) ? topL.data.video_data : null;
        if (!videoL) {
            if ((st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) return rwDetailIssueLegacy(st, (st.hostIdx || 0) + 1);
            return rwNextAfterDetail(st);
        }
        var itemL = toDetailItem(videoL, st.itemId);
        st.rw.current = itemL;
        st.rw.current.extra.content_type = num(videoL.content_type) || 0;
        if (!st.rw.novel && txt(videoL.related_novel_book_id)) st.rw.novel = { book_id: txt(videoL.related_novel_book_id) };
        var topDataL = isObj(topL.data) ? topL.data : {};
        if (isObj(videoL.video_relate_book) || isObj(topDataL.video_relate_book)) {
            var rbL = isObj(videoL.video_relate_book) ? videoL.video_relate_book : topDataL.video_relate_book;
            var bookL = isObj(rbL.book_info) ? rbL.book_info : rbL;
            var novelL = rwNormNovel(bookL);
            if (novelL) st.rw.novel = novelL;
        }
        rwSetCacheKey(st);
        return rwNextAfterDetail(st);
    }
    return rwDetailRetry(st, res);
}
function rwPlanIssue(st, stage, mode, hostIdx) {
    var d = st.d, params = hgDevicePairs(d);
    params.book_id = st.itemId;
    params.from = mode === 'album' ? 'single_col_same_ip_series' : 'select_panel_recommend';
    params.scene = '10'; params.session_uuid = st.planSession;
    params.user_is_login = st.auth ? '1' : '0';
    if (mode === 'album') params.filter_ids = st.itemId;
    return hgApiStep(st, stage, 'GET', HG_PATH_PLAN, params, null, HG_API_HOSTS, hostIdx);
}
function rwAlbumIssue(st, hostIdx) { return rwPlanIssue(st, 'x_rw_album', 'album', hostIdx); }
function rwRecIssue(st, hostIdx) { return rwPlanIssue(st, 'x_rw_rec', 'related', hostIdx); }
function rwPlanItems(top, mode) {
    var cells = isArr(top.data) ? top.data : [], out = [], seen = {}, i, list;
    function collect(cell) {
        var rows = hgSeriesList(cell.video_data || cell.cell_data || {});
        for (var k = 0; k < rows.length; k++) if (rows[k].id && !seen[rows[k].id]) { seen[rows[k].id] = 1; out.push(rows[k]); }
    }
    if (mode === 'album') {
        for (i = 0; i < cells.length; i++) if (isObj(cells[i]) && num(cells[i].show_type) === 547) collect(cells[i]);
        if (!out.length) for (i = 0; i < cells.length; i++) if (isObj(cells[i])) collect(cells[i]);
        return { items: out, generic: false };
    }
    for (i = 0; i < cells.length; i++) {
        if (isObj(cells[i]) && num(cells[i].show_type) === 160) {
            var rows = hgSeriesList(cells[i].video_data || cells[i].cell_data || {});
            if (rows.length) return { items: rows, generic: false };
        }
    }
    for (i = 0; i < cells.length; i++) {
        if (!isObj(cells[i])) continue;
        var any = hgSeriesList(cells[i].video_data || cells[i].cell_data || {});
        if (any.length) return { items: any, generic: num(cells[i].show_type) !== 160 };
    }
    return { items: out, generic: true };
}
function rwPlanFailNext(st, res, mode) {
    var stage = mode === 'album' ? 'x_rw_album' : 'x_rw_rec';
    var nextHost = function () { return (st.hostIdx || 0) + 1 < HG_API_HOSTS.length ? (mode === 'album' ? rwAlbumIssue(st, (st.hostIdx || 0) + 1) : rwRecIssue(st, (st.hostIdx || 0) + 1)) : null; };
    if (res.status !== 200 && res.status !== 0) return nextHost();
    var top = parseEnvelope(res.body);
    if (!top) return nextHost();
    var code = envCode(top);
    if (code !== 0) {
        if (code === '110001') return nextHost();
        return { top: null };
    }
    return { top: top };
}
function onRwAlbum(st, res) {
    var parsed = rwPlanFailNext(st, res, 'album');
    if (parsed && parsed.type === 'http') return parsed;
    if (!parsed || !parsed.top) st.rw.albumItems = [];
    else st.rw.albumItems = rwPlanItems(parsed.top, 'album').items;
    if (!st.rw.albumItems.length && !st.rw.albumFallbackTried) {
        var albumId = trim(txt(st.rw.current && st.rw.current.extra && st.rw.current.extra.album_id));
        if (albumId && albumId !== '0') {
            st.rw.albumFallbackTried = true;
            st.rw.albumFallbackId = albumId;
            return rwAlbumDetailIssue(st, 0);
        }
    }
    return rwRecIssue(st, 0);
}
function rwAlbumDetailIssue(st, hostIdx) {
    var params = hgDevicePairs(st.d);
    return hgApiStep(st, 'x_rw_album_detail', 'POST', HG_PATH_ALBUM, params, {
        album_id: st.rw.albumFallbackId,
        biz_param: { video_platform: 3 },
        need_video_detail_info: true,
        series_ids: []
    }, HG_API_HOSTS, hostIdx);
}
function rwAlbumDetailParse(top, albumId) {
    var data = isObj(top) && isObj(top.data) ? top.data : {};
    var raw = data.album_data;
    if (typeof raw === 'string') { try { raw = JSON.parse(raw); } catch (_) { raw = null; } }
    if (!isObj(raw)) return [];
    var rows = isArr(raw.series_list) && raw.series_list.length ? raw.series_list :
        (isArr(raw.video_list) ? raw.video_list : []);
    var out = [], i, row, sid, title, idx, ex, stxt;
    for (i = 0; i < rows.length; i++) {
        row = rows[i];
        if (!isObj(row)) continue;
        sid = txt(row.series_id_str) || txt(row.series_id) || txt(row.id);
        if (!sid || sid === '0') continue;
        title = trim(txt(row.series_title) || txt(row.title) || txt(row.name));
        if (!title) continue;
        ex = {};
        idx = num(row.season_index);
        if (idx > 0) ex.season_index = idx;
        if (row.series_status !== undefined) ex.series_status = num(row.series_status);
        if (row.content_type !== undefined) ex.content_type = num(row.content_type);
        if (row.episode_cnt !== undefined) ex.episode_count = num(row.episode_cnt);
        if (albumId) ex.album_id = albumId;
        stxt = hgApplyStatus(ex, row, null);
        out.push({
            source: SOURCE_ID, id: String(sid), item_id: String(sid), type: 'series',
            title: title, cover: jpegCover(txt(row.series_cover) || txt(row.cover) || txt(row.series_cover_url) || txt(row.cover_url) || txt(row.thumb_url)),
            description: txt(row.series_intro) || txt(row.intro) || txt(raw.album_intro),
            episode_count: num(row.episode_cnt), badges: stxt ? [stxt] : [], tags: [], extra: ex
        });
    }
    out.sort(function (a, b) {
        return num(a.extra && a.extra.season_index) - num(b.extra && b.extra.season_index);
    });
    return out;
}
function onRwAlbumDetail(st, res) {
    var hostIdx = st.hostIdx || 0, parsed = null;
    if (res.status === 200 || res.status === 0) {
        var top = parseEnvelope(res.body);
        if (top && envCode(top) === 0) parsed = rwAlbumDetailParse(top, st.rw.albumFallbackId);
        else if (top && envCode(top) === '110001' && hostIdx + 1 < HG_API_HOSTS.length) {
            return rwAlbumDetailIssue(st, hostIdx + 1);
        }
    } else if (hostIdx + 1 < HG_API_HOSTS.length) {
        return rwAlbumDetailIssue(st, hostIdx + 1);
    }
    if (parsed && parsed.length) st.rw.albumItems = parsed;
    if (st.rw && st.rw.fast) return rwFastHydrateStart(st);
    return rwRecIssue(st, 0);
}
function rwHydrateIssue(st, hostIdx) {
    var batch = st.rw.hyIds.slice(st.rw.hyIdx, st.rw.hyIdx + 10);
    st.rw.hyBatch = batch;
    if (!batch.length) {
        st.rw.hydrateDone = true;
        return rwMaybeDiscoverRaw(st);
    }
    return hgApiStep(st, 'x_rw_hydrate', 'POST', HG_PATH_SERIES_BATCH, hgDevicePairs(st.d), {
        series_id: batch.join(','),
        dr_scene: 'player',
        biz_param: {
            detail_page_version: 0, need_all_video_definition: false, need_mp4_align: false,
            source: 7, use_os_player: false, use_server_dns: false
        }
    }, HG_API_HOSTS, hostIdx);
}
function rwCopyHydrateIds(st) {
    var rw = st.rw, ids = [], i, item, ex, novel = rw.novel;
    var novelId = novel ? trim(txt(novel.book_id)) : '';
    for (i = 0; i < rw.albumItems.length; i++) {
        item = rw.albumItems[i];
        if (!item || !item.id || item.id === st.itemId) continue;
        ex = isObj(item.extra) ? item.extra : {};
        if (!num(ex.content_type) || !txt(ex.related_novel_book_id) || !txt(item.cover)) {
            if (ids.indexOf(item.id) < 0) ids.push(item.id);
        }
    }
    var keys = rw.matchKeys || [], candCount = 0;
    for (i = 0; i < rw.searchHits.length; i++) {
        item = rw.searchHits[i];
        if (!item || !item.id || item.id === st.itemId || ids.indexOf(item.id) >= 0) continue;
        var hitNovel = item.extra ? trim(txt(item.extra.related_novel_book_id)) : '';
        var sameBook = !!(novelId && hitNovel && hitNovel === novelId);
        if (!sameBook && !rwSameWork(item.title, keys)) continue;
        ids.push(item.id);
        candCount++;
        if (candCount >= 8) break;
    }
    rw.hyIds = ids;
    rw.hyIdx = 0;
    rw.hyBy = {};
    rw.hyStarted = true;
    return ids.length;
}
function rwHydrateCollect(st) {
    if (!rwCopyHydrateIds(st)) {
        st.rw.hydrateDone = true;
        return rwMaybeDiscoverRaw(st);
    }
    return rwHydrateIssue(st, 0);
}
function rwHydrateParse(st, res) {
    var top = parseEnvelope(res.body);
    if (!top || envCode(top) !== 0) return false;
    var data = isObj(top.data) ? top.data : {};
    var keys = Object.keys(data), ki;
    for (ki = 0; ki < keys.length; ki++) {
        var key = keys[ki], payload = data[key];
        if (!isObj(payload)) continue;
        var video = isObj(payload.video_data) ? payload.video_data : payload;
        if (!isObj(video)) continue;
        var id = txt(video.series_id_str) || txt(video.series_id) || key;
        if (!id || id === '0') continue;
        var det = toDetailItem(video, id);
        hgMergeDetailExtra(det, video, payload);
        st.rw.hyBy[id] = det;
    }
    return true;
}
function onRwHydrate(st, res) {
    var hostIdx = st.hostIdx || 0, parsed = false;
    if (res.status === 200 || res.status === 0) {
        var top = parseEnvelope(res.body);
        if (top && envCode(top) === 0) parsed = rwHydrateParse(st, res);
        else if (top && envCode(top) === '110001' && hostIdx + 1 < HG_API_HOSTS.length) {
            return rwHydrateIssue(st, hostIdx + 1);
        }
    } else if (hostIdx + 1 < HG_API_HOSTS.length) {
        return rwHydrateIssue(st, hostIdx + 1);
    }
    st.rw.hyIdx += (st.rw.hyBatch ? st.rw.hyBatch.length : 10);
    if (st.rw.hyIdx < st.rw.hyIds.length) return rwHydrateIssue(st, 0);
    st.rw.hydrateDone = true;
    return rwMaybeDiscoverRaw(st);
}
function onRwRec(st, res) {
    var parsed = rwPlanFailNext(st, res, 'related');
    if (parsed && parsed.type === 'http') return parsed;
    var recParsed = parsed && parsed.top ? rwPlanItems(parsed.top, 'related') : { items: [], generic: true };
    st.rw.recItems = recParsed.items;
    st.rw.recGeneric = recParsed.generic;
    var cur = st.rw.current, novel = st.rw.novel;
    var titleCore = rwCoreTitle(cur.title);
    var keys = [], novelKeys = [];
    if (novel) {
        var nt = [novel.short_title, novel.title];
        for (var i = 0; i < nt.length; i++) {
            var nc = rwCoreTitle(nt[i]);
            if (nc.length >= 2) {
                if (!st.rw.searchQuery) st.rw.searchQuery = nc;
                var nk = rwNormTitleKey(nc);
                if (nk && keys.indexOf(nk) < 0) keys.push(nk);
                if (nk && novelKeys.indexOf(nk) < 0) novelKeys.push(nk);
            }
        }
    }
    if (titleCore.length >= 2) {
        if (!st.rw.searchQuery) st.rw.searchQuery = titleCore;
        var tk = rwNormTitleKey(titleCore);
        if (tk && keys.indexOf(tk) < 0) keys.push(tk);
    }
    st.rw.matchKeys = keys;
    st.rw.novelKeys = novelKeys;
    st.rw.comicQuery = rwComicGenre(cur, novel);
    st.rw.isComic = rwIsComicItem(cur, novel);
    if (!st.rw.isComic && st.rw.recGeneric && (st.rw.comicQuery || st.rw.searchQuery)) {
        return rwRelSearchIssue(st, 0);
    }
    if (st.rw.searchQuery) return rwTitleSearchIssue(st, 0);
    return rwAfterSearch(st);
}
function rwRelSearchIssue(st, hostIdx) {
    var query = st.rw.comicQuery || st.rw.searchQuery;
    return signedStep(st, HG_PATH_SEARCH, rwSearchParams(st, query, 'content_type_short_play'), HG_READ_HOSTS, hostIdx, 'x_rw_rel_search', HG_PROFILE_LEGACY);
}
function onRwRelSearch(st, res) {
    var top = null, envelopeOk = false;
    if (res.status === 200 || res.status === 0) {
        top = parseEnvelope(res.body);
        if (top) {
            var rc = envCode(top);
            if (rc === 0) envelopeOk = true;
            else if (rc === '110001') {
                top = null;
                if ((st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) return rwRelSearchIssue(st, (st.hostIdx || 0) + 1);
            } else {
                // Valid-envelope business error: stop retrying hosts.
                st.rw.relHits = [];
                st.rw.relSearchDone = true;
                if (st.rw.searchQuery) { st.rw.searchDone = true; return rwTitleSearchIssue(st, 0); }
                return rwAfterSearch(st);
            }
        }
    } else if ((st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) {
        return rwRelSearchIssue(st, (st.hostIdx || 0) + 1);
    }
    if (!envelopeOk && !top && (res.status === 200 || res.status === 0) && (st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) {
        return rwRelSearchIssue(st, (st.hostIdx || 0) + 1);
    }
    st.rw.relHits = envelopeOk ? rwParseSearch(top) : [];
    st.rw.relSearchDone = true;
    if (st.rw.searchQuery) {
        st.rw.searchDone = true;
        return rwTitleSearchIssue(st, 0);
    }
    return rwAfterSearch(st);
}
function rwSearchParams(st, query, filter) {
    var p = hgBaseParams(st.d);
    p._rticket = String((new Date()).getTime());
    p.query = query; p.count = '20'; p.offset = '0'; p.tab_type = '11';
    p.use_correct = 'true'; p.bookshelf_search_plan = '4';
    p.search_source = '1'; p.tab_name = 'feed'; p.bookstore_tab = '16';
    p.user_is_login = st.auth ? '1' : '0';
    if (filter) p.selected_items = filter;
    return p;
}
function rwTitleSearchIssue(st, hostIdx) {
    return signedStep(st, HG_PATH_SEARCH, rwSearchParams(st, st.rw.searchQuery, ''), HG_READ_HOSTS, hostIdx, 'x_rw_search', HG_PROFILE_LEGACY);
}
function rwComicSearchIssue(st, hostIdx) {
    return signedStep(st, HG_PATH_SEARCH, rwSearchParams(st, st.rw.comicQuery, 'content_type_dynamic_comic'), HG_READ_HOSTS, hostIdx, 'x_rw_comic_search', HG_PROFILE_LEGACY);
}
function rwParseSearch(top) {
    var tabs = isArr(top.search_tabs) ? top.search_tabs : [], tab = null, i;
    for (i = 0; i < tabs.length; i++) if (isObj(tabs[i]) && num(tabs[i].tab_type) === 11) { tab = tabs[i]; break; }
    if (!tab && tabs.length && isObj(tabs[0])) tab = tabs[0];
    if (!tab || !tab.data) return [];
    var items = hgSeriesList(tab.data);
    if (!items.length) {
        var rows = videos(tab.data);
        for (i = 0; i < rows.length; i++) {
            var it = toItem(rows[i]);
            if (it.id && it.title) items.push(it);
        }
    }
    return items;
}
function rwAfterSearch(st) {
    if (st.rw.searchQuery && !st.rw.searchDone) {
        st.rw.searchDone = true;
        if (!st.rw.searchIssueDone) { st.rw.searchIssueDone = true; return rwTitleSearchIssue(st, 0); }
    }
    if (st.rw.comicQuery && !st.rw.comicSearchDone) {
        st.rw.comicSearchDone = true;
        return rwComicSearchIssue(st, 0);
    }
    return rwMaybeDiscover(st);
}
function rwMaybeDiscover(st) {
    if (!st.rw.hyStarted) return rwHydrateCollect(st);
    return rwMaybeDiscoverRaw(st);
}
function rwMaybeDiscoverRaw(st) {
    if (st.rw.discoverDone) return rwFinalize(st);
    st.rw.discoverDone = true;
    var count = st.rw.comicHits.length;
    var recs = st.rw.recGeneric ? [] : (st.rw.recItems || []), i;
    for (i = 0; i < recs.length && count < 6; i++) if (rwIsComicItem(recs[i], st.rw.novel)) count++;
    if (st.rw.comicSearchDone && st.rw.comicHits.length === 0 && st.rw.comicQuery) {
        // search failed or returned no comic hits; still try discover for comic titles
    }
    if (st.rw.isComic && count < 6) return rwDiscoverIssue(st, 0);
    return rwFinalize(st);
}
function rwDiscoverIssue(st, hostIdx) {
    var d = st.d, ch = discoverChannel('漫剧'), p = hgDevicePairs(d);
    p.tab_type = ch.req; p.offset = '0'; p.client_req_type = '3';
    p.bottom_tab_type = ch.bottom; p.bottom_tab_type_list = '7,0,1,2,3,4';
    return hgApiStep(st, 'x_rw_discover', 'GET', HG_PATH_DISCOVER, p, null, HG_API_HOSTS, hostIdx);
}
function onRwDiscover(st, res) {
    if (res.status === 200 || res.status === 0) {
        var top = parseEnvelope(res.body);
        if (top && envCode(top) === 0) {
            var data = isObj(top.data) ? top.data : {};
            var tabs = isArr(data.tab_item) ? data.tab_item : [], chosen = null, i;
            for (i = 0; i < tabs.length; i++) if (isObj(tabs[i]) && num(tabs[i].tab_type) === 36) { chosen = tabs[i]; break; }
            if (!chosen) for (i = 0; i < tabs.length; i++) if (isObj(tabs[i]) && isArr(tabs[i].cell_data)) { chosen = tabs[i]; break; }
            st.rw.discoverItems = chosen ? hgSeriesList(chosen.cell_data || {}) : [];
        }
    }
    return rwFinalize(st);
}
function onRwSearch(st, res, isComic) {
    var issue = function (host) { return isComic ? rwComicSearchIssue(st, host) : rwTitleSearchIssue(st, host); };
    var top = null, envelopeOk = false, businessError = false;
    if (res.status === 200 || res.status === 0) {
        top = parseEnvelope(res.body);
        if (top) {
            var code = envCode(top);
            if (code === 0) envelopeOk = true;
            else if (code === '110001') {
                top = null;
                if ((st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) return issue((st.hostIdx || 0) + 1);
            } else {
                top = null;
                businessError = true;
            }
        }
    } else if ((st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) {
        return issue((st.hostIdx || 0) + 1);
    }
    if (!top && !businessError && (res.status === 200 || res.status === 0) && (st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) {
        return issue((st.hostIdx || 0) + 1);
    }
    var items = envelopeOk ? rwParseSearch(top) : [];
    if (isComic) { st.rw.comicHits = items; st.rw.comicSearchDone = true; }
    else { st.rw.searchHits = items; st.rw.searchDone = true; }
    if (!isComic && st.rw.comicQuery && !st.rw.comicSearchDone) {
        st.rw.comicSearchDone = true;
        return rwComicSearchIssue(st, 0);
    }
    return rwMaybeDiscover(st);
}
function rwSeasonLabel(item) {
    var idx = item && item.extra ? num(item.extra.season_index) : 0;
    return idx > 0 ? ('第' + idx + '季') : '';
}
function rwFinalize(st) {
    var rw = st.rw, current = rw.current, novel = rw.novel, hy = rw.hyBy || {};
    var curId = st.itemId;
    var adapt = [], seen = {}, i, item, id, sameBook, kind, label, isCur;
    function addAdapt(obj) {
        if (!obj || !isObj(obj.item) || !obj.item.id || seen[obj.item.id]) return;
        seen[obj.item.id] = 1;
        adapt.push(obj);
    }
    function hydrateItem(it) {
        if (!it || !it.id) return it;
        var det = hy[it.id];
        return det ? rwMergeItem(it, det) : it;
    }
    if (!novel) {
        var hkeys = Object.keys(hy), hk;
        for (hk = 0; hk < hkeys.length; hk++) {
            var hd = hy[hkeys[hk]];
            var rn = hd && hd.extra && hd.extra.related_novel;
            var norm = rwNormNovel(rn);
            if (norm) { novel = norm; break; }
        }
    }
    if (novel) {
        rw.novel = novel;
        var nt = [novel.short_title, novel.title], ni, nc, nk;
        for (ni = 0; ni < nt.length; ni++) {
            nc = rwCoreTitle(nt[ni]);
            if (nc.length < 2) continue;
            nk = rwNormTitleKey(nc);
            if (nk && rw.novelKeys.indexOf(nk) < 0) rw.novelKeys.push(nk);
            if (nk && rw.matchKeys.indexOf(nk) < 0) rw.matchKeys.push(nk);
        }
        if (novel.short_title || novel.title) {
            var firstTitle = rwCoreTitle(novel.short_title || novel.title);
            if (!rw.searchQuery && firstTitle.length >= 2) rw.searchQuery = firstTitle;
        }
    }
    for (i = 0; i < rw.albumItems.length; i++) {
        item = rw.albumItems[i];
        if (!item || !item.id) continue;
        item = hydrateItem(item);
        isCur = item.id === curId;
        kind = 'season';
        label = rwSeasonLabel(item);
        if (isCur) {
            item = rwMergeItem(item, current);
            if (current.tags.length && !item.tags.length) item.tags = current.tags;
        }
        addAdapt({ item: item, kind: kind, label: label, current: isCur });
    }
    if (!seen[curId]) {
        var curCopy = rwMergeItem(current, {});
        adapt.unshift({
            item: curCopy,
            kind: novel ? 'same_novel' : 'same_title',
            label: '',
            current: true
        });
        seen[curId] = 1;
    }
    var novelId = novel ? trim(txt(novel.book_id)) : '';
    var candidates = 0;
    for (i = 0; i < rw.searchHits.length && candidates < 8; i++) {
        item = rw.searchHits[i];
        if (!item || !item.id || seen[item.id]) continue;
        item = hydrateItem(item);
        var hitNovelId = item.extra ? trim(txt(item.extra.related_novel_book_id)) : '';
        sameBook = !!(novelId && hitNovelId && hitNovelId === novelId);
        if (!sameBook && !rwSameWork(item.title, rw.matchKeys)) continue;
        seen[item.id] = 1;
        kind = 'same_title';
        if (novel && (sameBook || rwSameWork(item.title, rw.novelKeys))) kind = 'same_novel';
        label = rwSeasonLabel(item);
        adapt.push({ item: item, kind: kind, label: label, current: false });
        candidates++;
    }
    var adaptIds = {}, comicSeen = {}, comics = [];
    for (i = 0; i < adapt.length; i++) if (adapt[i].item && adapt[i].item.id) adaptIds[adapt[i].item.id] = true;
    function addComic(it) {
        if (!it || !it.id || comics.length >= 12 || comicSeen[it.id] || seen[it.id] || it.id === curId) return;
        comicSeen[it.id] = true;
        if (!isObj(it.extra)) it.extra = {};
        if (!num(it.extra.content_type)) it.extra.content_type = 1004;
        comics.push(it);
    }
    var comicCell = rw.recGeneric ? [] : (rw.recItems || []);
    for (i = 0; i < rw.comicHits.length; i++) addComic(rw.comicHits[i]);
    for (i = 0; i < comicCell.length; i++) if (rwIsComicItem(comicCell[i], novel)) addComic(comicCell[i]);
    for (i = 0; i < rw.discoverItems.length; i++) addComic(rw.discoverItems[i]);
    var recPool;
    if (rw.recGeneric) {
        recPool = rw.isComic ? [] : (rw.relHits || []);
    } else {
        recPool = (rw.recItems && rw.recItems.length) ? rw.recItems : (rw.isComic ? [] : (rw.relHits || []));
    }
    var recSeen = {}, recs = [];
    for (i = 0; i < recPool.length; i++) {
        item = recPool[i];
        if (!item || !item.id || item.id === curId || seen[item.id] || comicSeen[item.id] || recSeen[item.id]) continue;
        if (rw.isComic && rwIsComicItem(item, novel)) continue;
        recSeen[item.id] = true;
        recs.push(item);
    }
    var cleanNovel = novel ? rwNormNovel(novel) : null;
    var outResult = {
        novel: cleanNovel, current_id: curId,
        adaptations: adapt, comics: comics, recommends: recs
    };
    if (st.rw && st.rw.cacheKey) hgRwCachePut(st.rw.cacheKey, outResult);
    if (st.rw && st.rw.initialCacheKey && st.rw.initialCacheKey !== st.rw.cacheKey) {
        hgRwCachePut(st.rw.initialCacheKey, outResult);
    }
    return ok(outResult);
}

/* ---------------------------------------------------------------- extended operations start/resume */
/* ---------------------------------------------------------------- cloud library (history / favorites / likes / follow / reserve / progress) */
var HG_CLOUD_CACHE = {};
var HG_CLOUD_CACHE_ORDER = [];
var HG_CLOUD_CACHE_TTL = 60000;
function hgCloudAuthKey(st) {
    var a = st && isObj(st.auth) ? st.auth : {};
    return hex(md5(utf8(txt(a.cookie) + '|' + txt(a.token) + '|' + txt(a.user_id))));
}
function hgCloudKey(st, op, extra) {
    return op + '|' + (extra || '') + '|' + hgCloudAuthKey(st);
}
function hgCloudCacheGet(key) {
    var entry = HG_CLOUD_CACHE[key];
    if (!entry) return null;
    if ((new Date()).getTime() - entry.at > HG_CLOUD_CACHE_TTL) {
        delete HG_CLOUD_CACHE[key];
        var oi = HG_CLOUD_CACHE_ORDER.indexOf(key);
        if (oi >= 0) HG_CLOUD_CACHE_ORDER.splice(oi, 1);
        return null;
    }
    return entry.data;
}
function hgCloudCachePut(key, data) {
    if (!key) return;
    var oi = HG_CLOUD_CACHE_ORDER.indexOf(key);
    if (oi >= 0) HG_CLOUD_CACHE_ORDER.splice(oi, 1);
    HG_CLOUD_CACHE_ORDER.push(key);
    HG_CLOUD_CACHE[key] = { at: (new Date()).getTime(), data: data };
    while (HG_CLOUD_CACHE_ORDER.length > 32) {
        var old = HG_CLOUD_CACHE_ORDER.shift();
        if (old !== key) delete HG_CLOUD_CACHE[old];
    }
}
function hgCloudCacheClear(prefix) {
    var keep = [], i, key;
    for (i = 0; i < HG_CLOUD_CACHE_ORDER.length; i++) {
        key = HG_CLOUD_CACHE_ORDER[i];
        if (key.indexOf(prefix) === 0) delete HG_CLOUD_CACHE[key];
        else keep.push(key);
    }
    HG_CLOUD_CACHE_ORDER = keep;
}
function hgLibJsonString(v) {
    var out = '"', i, c, code;
    for (i = 0; i < v.length; i++) {
        c = v.charAt(i);
        code = v.charCodeAt(i);
        if (c === '"' || c === '\\') out += '\\' + c;
        else if (c === '\n') out += '\\n';
        else if (c === '\r') out += '\\r';
        else if (c === '\t') out += '\\t';
        else if (code < 32 || code === 0x2028 || code === 0x2029) out += '\\u' + ('0000' + code.toString(16)).slice(-4);
        else out += c;
    }
    return out + '"';
}
function hgLibJsonBody(v) {
    if (v === null || v === undefined) return 'null';
    if (typeof v === 'string') return hgLibJsonString(v);
    if (typeof v === 'number') return isFinite(v) ? String(v) : 'null';
    if (typeof v === 'boolean') return v ? 'true' : 'false';
    if (isArr(v)) {
        var a = [], i;
        for (i = 0; i < v.length; i++) a.push(hgLibJsonBody(v[i]));
        return '[' + a.join(',') + ']';
    }
    if (isObj(v)) {
        if (Object.prototype.hasOwnProperty.call(v, '__raw')) return String(v.__raw);
        var keys = [], k, o = [];
        for (k in v) if (Object.prototype.hasOwnProperty.call(v, k) && v[k] !== undefined) keys.push(k);
        for (i = 0; i < keys.length; i++) o.push(hgLibJsonString(keys[i]) + ':' + hgLibJsonBody(v[keys[i]]));
        return '{' + o.join(',') + '}';
    }
    return 'null';
}
function hgLibRawNum(s) {
    s = trim(txt(s));
    return { __raw: /^-?[0-9]+$/.test(s) ? s : hgLibJsonString(s) };
}
function hgLibErrText(top) {
    var base = isObj(top.BaseResp) ? top.BaseResp : {};
    return (txt(top.debug_info) || txt(base.StatusMessage) || txt(top.message) ||
        txt(top.Message) || txt(top.data && top.data.description)).toLowerCase();
}
function hgLibFailCode(code, top) {
    var n = parseInt(code, 10);
    if (n === 401 || n === 40100 || n === 403 || n === 40300) return fail('unauthorized', '请先登录');
    return mapCode(code);
}
function hgLibGetStep(st, stage, path, extra, hostIdx) {
    var p = hgBaseParams(st.d), k;
    if (extra) for (k in extra) if (Object.prototype.hasOwnProperty.call(extra, k)) p[k] = extra[k];
    return signedStep(st, path, p, HG_READ_HOSTS, hostIdx, stage, HG_PROFILE_LEGACY);
}
function hgLibPostStep(st, stage, path, bodyObj, hostIdx, extraHeaders) {
    var d = st.d, params = hgBaseParams(d);
    params._rticket = String((new Date()).getTime());
    var query = qencode(params), bodyText = hgLibJsonBody(bodyObj), bytes = utf8(bodyText);
    var gz = gzipStored(bytes), ts = nowSec(), host = HG_READ_HOSTS[hostIdx % HG_READ_HOSTS.length];
    var headers = {
        'User-Agent': hgUserAgent(d, HG_VCODE),
        'Accept': 'application/json; charset=utf-8',
        'Accept-Encoding': 'gzip',
        'Content-Type': 'application/json; charset=utf-8',
        'Content-Encoding': 'gzip',
        'Cookie': hgCookie(d, hgAuthCookie(st)),
        'x-helios': helios(ts, rnd32(), HG_PROFILE_LEGACY),
        'x-medusa': medusa(path + '?' + query, ts, d.DeviceID, gz)
    };
    var authToken = hgAuthToken(st);
    if (authToken) headers['x-tt-token'] = authToken;
    if (extraHeaders) for (var eh in extraHeaders) if (Object.prototype.hasOwnProperty.call(extraHeaders, eh)) headers[eh] = extraHeaders[eh];
    st.stage = stage;
    st.hostIdx = hostIdx;
    return {
        type: 'http',
        request: {
            method: 'POST', url: 'https://' + host + path + '?' + query,
            headers: headers, body_base64: b64(gz)
        },
        state: st
    };
}
function hgLibReadTop(st, res, reissue) {
    if (res.status === 401 || res.status === 403) return { err: fail('unauthorized', '请先登录') };
    if (res.status !== 200 && res.status !== 0) {
        if ((st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) return { err: reissue(st, (st.hostIdx || 0) + 1) };
        return { err: fail('upstream', 'source request failed') };
    }
    var top = parseEnvelope(res.body);
    if (!top) {
        if ((st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) return { err: reissue(st, (st.hostIdx || 0) + 1) };
        return { err: fail('upstream', 'invalid source response') };
    }
    var code = envCode(top);
    if (code !== 0) {
        if (code === '110001' && (st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) {
            return { err: reissue(st, (st.hostIdx || 0) + 1) };
        }
        return { err: hgLibFailCode(code, top) };
    }
    return { err: null, top: top };
}
function hgLibCategoryOf(video, detail) {
    var raw = (txt(detail && detail.video_category_type) || txt(video && video.video_category_type)).toLowerCase();
    if (raw.indexOf('ai') >= 0) return 'AI剧';
    if (raw.indexOf('comic') >= 0 || raw.indexOf('man') >= 0) return '漫剧';
    var usage = num(detail && detail.ai_usage_type);
    if (!usage) usage = num(video && video.ai_usage_type);
    if (usage === 1) return '漫剧';
    return '真人剧';
}
function hgLibCategoryTags(raw) {
    var list = raw, out = [], i, row;
    if (typeof raw === 'string') {
        if (!raw || raw === '[]') return [];
        try { list = JSON.parse(raw); } catch (_) { return []; }
    }
    if (!isArr(list)) return [];
    for (i = 0; i < list.length; i++) {
        row = list[i];
        if (isObj(row)) {
            if (txt(row.name)) out.push(txt(row.name));
        } else if (txt(row)) out.push(txt(row));
    }
    return out;
}
function hgLibFirstVid(video) {
    var list = isArr(video && video.video_list) ? video.video_list : [], best = '', bi = 1 << 30, i, row, idx, vid;
    for (i = 0; i < list.length; i++) {
        row = list[i];
        if (!isObj(row)) continue;
        vid = txt(row.vid);
        if (!vid) continue;
        idx = num(row.vid_index);
        if (idx <= 0) idx = i + 1;
        if (idx < bi) { bi = idx; best = vid; }
    }
    return best;
}
function libFavoritesStart(st) {
    var key = hgCloudKey(st, 'favorites', txt(st.args.cursor) + '|' + String(st.limit));
    var cached = hgCloudCacheGet(key);
    st.cloudKey = key;
    if (cached) return ok(cached);
    if (!st.auth || !st.auth.user_id) {
        return hgApiStep(st, 'x_lib_user', 'GET', HG_PATH_USER_INFO, hgDevicePairs(st.d), null, HG_API_HOSTS, 0);
    }
    return libFavoritesIssue(st, 0);
}
function libUserIdIssue(st, hostIdx) {
    return hgApiStep(st, 'x_lib_user', 'GET', HG_PATH_USER_INFO, hgDevicePairs(st.d), null, HG_API_HOSTS, hostIdx);
}
function onLibUser(st, res) {
    var err = hgApiFailure(st, res, HG_API_HOSTS, libUserIdIssue);
    if (err) return err;
    var top = parseEnvelope(res.body), data = isObj(top.data) ? top.data : {};
    var uid = txt(data.user_id) || txt(data.user_id_str) || txt(data.uid);
    if (!uid || uid === '0') uid = txt(data.biz_user_id);
    if (!uid || uid === '0') return fail('unauthorized', '请先登录');
    st.auth.user_id = uid;
    return libFavoritesIssue(st, 0);
}
function libFavoritesIssue(st, hostIdx) {
    return hgLibGetStep(st, 'x_lib_fav_list', HG_PATH_SHELF_LIST, { target_user_id: st.auth.user_id }, hostIdx);
}
function onLibFavList(st, res) {
    var r = hgLibReadTop(st, res, libFavoritesIssue);
    if (r.err) return r.err;
    var top = r.top, data = isObj(top.data) ? top.data : top;
    var rows = isArr(data.video_shelf_info) ? data.video_shelf_info :
        (isArr(top.video_shelf_info) ? top.video_shelf_info : []);
    var ids = [], seen = {}, i, row, id;
    for (i = 0; i < rows.length; i++) {
        row = rows[i];
        if (!isObj(row)) continue;
        id = txt(row.series_id) || txt(row.series_id_str) || txt(row.book_id) || txt(row.book_id_str) || txt(row.item_id);
        if (id && id !== '0' && !seen[id]) { seen[id] = 1; ids.push(id); }
    }
    st.favIds = ids;
    var offset = Math.max(0, num(st.args.cursor)), count = st.limit;
    var pageIds = ids.slice(offset, offset + count);
    st.favPageIds = pageIds;
    var next = offset + pageIds.length < ids.length ? String(offset + pageIds.length) : '';
    st.favNext = next;
    if (!pageIds.length) return ok({ items: [], has_more: false, next_cursor: '', total: ids.length });
    var reqIds = [];
    for (i = 0; i < pageIds.length; i++) reqIds.push(hgLibRawNum(pageIds[i]));
    st.favPackBody = { book_pack_channel: 'bookshelf', req_ids: reqIds };
    return hgLibPostStep(st, 'x_lib_fav_pack', HG_PATH_BOOK_PACK, st.favPackBody, 0);
}
function libFavPackIssue(st, hostIdx) {
    return hgLibPostStep(st, 'x_lib_fav_pack', HG_PATH_BOOK_PACK, st.favPackBody, hostIdx);
}
function onLibFavPack(st, res) {
    var r = hgLibReadTop(st, res, libFavPackIssue);
    if (r.err) return r.err;
    var top = r.top, data = isObj(top.data) ? top.data : {};
    var items = [], i, id, entry, base, title, cover, cnt;
    var pageIds = st.favPageIds || [];
    for (i = 0; i < pageIds.length; i++) {
        id = pageIds[i];
        entry = isObj(data[id]) ? data[id] : null;
        base = entry && isObj(entry.base_info) ? entry.base_info : (entry || {});
        title = trim(txt(base.series_title) || txt(base.title) || txt(base.name)) || ('收藏 ' + id);
        cover = jpegCover(txt(base.series_cover) || txt(base.cover));
        cnt = num(base.episode_cnt) || num(base.episode_count);
        items.push({
            source: SOURCE_ID, id: String(id), item_id: String(id), type: 'series',
            title: title, cover: cover, description: txt(base.series_intro),
            episode_count: cnt, badges: [], tags: [],
            extra: { favorite: true, is_series: true }
        });
    }
    var next = st.favNext || '';
    var favResult = { items: items, has_more: next !== '', next_cursor: next, total: (st.favIds || []).length };
    hgCloudCachePut(st.cloudKey, favResult);
    return ok(favResult);
}
var HG_HISTORY_TYPES = [2, 3, 4];
function libHistoryDecodeCursor(raw) {
    var out = { o: [0, 0, 0], d: [false, false, false] };
    var s = trim(txt(raw));
    if (!s) return out;
    if (s.indexOf('h1.') === 0) {
        var c = hgDecCursor('h1.', s);
        if (isArr(c.o) && isArr(c.d) && c.o.length === 3 && c.d.length === 3) {
            for (var i = 0; i < 3; i++) {
                out.o[i] = Math.max(0, num(c.o[i]));
                out.d[i] = truthy(c.d[i]);
            }
            return out;
        }
        throw new Error('cursor');
    }
    if (/^[0-9]+$/.test(s)) {
        out.o[0] = num(s);
        return out;
    }
    throw new Error('cursor');
}
function libHistoryTimeMs(v) {
    var n = num(v);
    if (n <= 0) return 0;
    if (n > 100000000000) return n;
    if (n > 1000000000) return n * 1000;
    return 0;
}
function libHistoryIssue(st, hostIdx) {
    return libHistoryNextIssue(st);
}
function libHistoryNextIssue(st) {
    while (st.histIndex < 3 && st.histDone[st.histIndex]) st.histIndex++;
    if (st.histIndex >= 3) return libHistoryFinish(st);
    st.histReqType = HG_HISTORY_TYPES[st.histIndex];
    st.histReqOffset = st.histOffsets[st.histIndex];
    return libHistoryTypeIssue(st, 0);
}
function libHistoryTypeIssue(st, hostIdx) {
    var count = Math.min(st.limit, 100);
    var params = {
        book_type: String(st.histReqType), full_field: 'false',
        is_first_load: st.histReqOffset === 0 ? 'true' : 'false',
        last_min_read_timestamp_ms: '0', limit: String(count), offset: String(st.histReqOffset),
        query_soft_deleted: 'false'
    };
    return hgLibGetStep(st, 'x_lib_history', HG_PATH_HISTORY_LIST, params, hostIdx);
}
function libHistoryParseRow(row, type) {
    if (!isObj(row) || truthy(row.is_delete)) return null;
    var id = txt(row.book_id_str) || txt(row.book_id) || txt(row.series_id_str) || txt(row.series_id);
    if (!id || id === '0') return null;
    var vid = txt(row.vid);
    if (!vid || vid === '0') vid = txt(row.item_id_str) || txt(row.item_id);
    var bookType = num(row.book_type) || type || 2;
    var index = num(row.vid_index);
    if (index <= 0) index = num(row.chapter_index);
    var episodes = num(row.episode_cnt);
    if (bookType === 4) { index = Math.max(index, 1); episodes = Math.max(episodes, 1); }
    var readTs = libHistoryTimeMs(num(row.read_timestamp_ms) || num(row.update_timestamp_ms) ||
        num(row.read_timestamp) || num(row.read_time) || num(row.last_read_time) ||
        num(row.update_time) || num(row.modify_time));
    var posMs = num(row.current_play_position);
    var durMs = num(row.duration);
    return {
        source: SOURCE_ID, id: String(id), item_id: String(id), type: 'series',
        title: txt(row.book_name), cover: jpegCover(txt(row.thumb_url) || txt(row.cover)),
        description: '', episode_count: episodes, badges: [], tags: [],
        extra: {
            vid: vid, episode_id: vid, vid_index: Math.max(index, 0), episode_index: Math.max(index, 0),
            last_episode: Math.max(index, 0), last_episode_id: vid, episode_count: episodes,
            finished: episodes > 0 && index >= episodes,
            book_type: bookType,
            position_sec: Math.floor(posMs / 1000), position_ms: posMs,
            duration_sec: Math.floor(durMs / 1000), duration_ms: durMs,
            history: true, is_series: true, read_timestamp_ms: readTs, updated_at: readTs
        }
    };
}
function libHistoryPrefer(cand, cur) {
    var ce = cand.extra || {}, ke = cur.extra || {};
    var ci = num(ce.vid_index) || num(ce.episode_index), ki = num(ke.vid_index) || num(ke.episode_index);
    if (ci !== ki) return ci > ki;
    var cp = num(ce.position_ms), kp = num(ke.position_ms);
    if (cp !== kp) return cp > kp;
    return num(ce.updated_at) > num(ke.updated_at);
}
function libHistoryMerge(cur, cand) {
    var best = cur, other = cand;
    if (libHistoryPrefer(cand, cur)) { best = cand; other = cur; }
    if (!best.title && other.title) best.title = other.title;
    if (!best.cover && other.cover) best.cover = other.cover;
    if (!best.description && other.description) best.description = other.description;
    if (!best.episode_count && other.episode_count) best.episode_count = other.episode_count;
    var be = best.extra, oe = other.extra || {};
    if (!be.vid && oe.vid && num(be.vid_index) === num(oe.vid_index)) {
        be.vid = oe.vid; be.episode_id = oe.episode_id || oe.vid; be.last_episode_id = oe.last_episode_id || oe.vid;
    }
    if (!num(be.duration_ms) && oe.duration_ms && num(be.vid_index) === num(oe.vid_index)) {
        be.duration_ms = oe.duration_ms; be.duration_sec = oe.duration_sec;
    }
    if ((num(be.episode_count) || 0) < (num(oe.episode_count) || 0)) {
        be.episode_count = oe.episode_count;
        if ((best.episode_count || 0) < (num(oe.episode_count) || 0)) best.episode_count = num(oe.episode_count);
    }
    if (!be.book_type && oe.book_type) be.book_type = oe.book_type;
    return best;
}
function libHistoryPush(st, item) {
    if (!item) return;
    var idx = st.histSeen[item.id];
    if (idx === undefined) {
        st.histSeen[item.id] = st.histItems.length;
        st.histItems.push(item);
    } else {
        st.histItems[idx] = libHistoryMerge(st.histItems[idx], item);
    }
}
function libHistoryFinish(st) {
    var items = st.histItems.slice();
    items.sort(function (a, b) {
        return num(b.extra && b.extra.updated_at) - num(a.extra && a.extra.updated_at);
    });
    var any = false, i, total = 0;
    for (i = 0; i < 3; i++) {
        if (!st.histDone[i]) any = true;
        total += num(st.histTotals[i]);
    }
    if (total < items.length) total = items.length;
    var next = '';
    if (any) next = hgEncCursor('h1.', { o: st.histOffsets, d: st.histDone });
    return ok({ items: items, has_more: next !== '', next_cursor: next, total: total });
}
function onLibHistory(st, res) {
    var r = hgLibReadTop(st, res, function (s, h) { return libHistoryTypeIssue(s, h); });
    if (r.err) {
        if (r.err.code === 'unauthorized') return r.err;
        if (st.histIndex === 0 && st.histReqOffset === 0 && st.histItems.length === 0) return r.err;
        st.histDone[st.histIndex] = true;
        st.histIndex++;
        return libHistoryNextIssue(st);
    }
    var top = r.top, data = isObj(top.data) ? top.data : {};
    var rows = isArr(data.data_list) ? data.data_list : [], i;
    for (i = 0; i < rows.length; i++) libHistoryPush(st, libHistoryParseRow(rows[i], st.histReqType));
    var offset = st.histReqOffset, rawLen = rows.length;
    var nextOffset = offset + rawLen;
    var explicitNext = num(data.next_offset);
    if (explicitNext > offset) nextOffset = explicitNext;
    if (nextOffset <= offset && rawLen > 0) nextOffset = offset + rawLen;
    var total = num(data.total);
    var hasMore;
    if (typeof data.has_more === 'boolean') hasMore = data.has_more && rawLen > 0;
    else if (data.has_more !== undefined && data.has_more !== null) hasMore = truthy(data.has_more) && rawLen > 0;
    else hasMore = rawLen > 0 && (total === 0 || nextOffset < total);
    st.histTotals[st.histIndex] = Math.max(num(st.histTotals[st.histIndex]), total);
    st.histOffsets[st.histIndex] = hasMore ? nextOffset : nextOffset;
    st.histDone[st.histIndex] = !hasMore;
    st.histIndex++;
    return libHistoryNextIssue(st);
}
function libLikesIssue(st, hostIdx) {
    var offset = Math.max(0, num(st.cursor)), count = Math.min(st.limit, 100);
    var key = hgCloudKey(st, 'likes', String(offset) + '|' + String(st.limit));
    st.cloudKey = key;
    if (hostIdx === 0) {
        var cached = hgCloudCacheGet(key);
        if (cached) return ok(cached);
    }
    return hgLibGetStep(st, 'x_lib_likes', HG_PATH_LIKE_LIST, {
        object_type_list: '6,15,10', action_type: '3',
        offset: String(offset), count: String(count)
    }, hostIdx);
}
function onLibLikes(st, res) {
    var r = hgLibReadTop(st, res, libLikesIssue);
    if (r.err) return r.err;
    var top = r.top, data = isObj(top.data) ? top.data : {};
    var rows = isArr(data.mixed_data_list) ? data.mixed_data_list : [], items = [], i, row;
    for (i = 0; i < rows.length && items.length < st.limit; i++) {
        row = rows[i];
        if (!isObj(row)) continue;
        var video = isObj(row.video_data) ? row.video_data : (isObj(row.video) ? row.video : null);
        var vdetail = isObj(row.video_detail_info) ? row.video_detail_info : null;
        if (vdetail && isObj(vdetail.video_detail_info)) vdetail = vdetail.video_detail_info;
        if (!video && vdetail) video = isObj(vdetail.video) ? vdetail.video : vdetail;
        if (video && isObj(video.video_detail)) {
            if (!vdetail) vdetail = video.video_detail;
            else if (isObj(video.video_detail.video_detail_info)) vdetail = video.video_detail.video_detail_info;
        }
        if (isObj(row.video_detail) && !vdetail) {
            vdetail = isObj(row.video_detail.video_detail_info) ? row.video_detail.video_detail_info : row.video_detail;
        }
        if (!video) continue;
        var vlist = isArr(video.video_list) ? video.video_list : (vdetail && isArr(vdetail.video_list) ? vdetail.video_list : []);
        var firstVideo = vlist.length && isObj(vlist[0]) ? vlist[0] : {};
        var id = txt(video.series_id) || txt(video.series_id_str) || txt(video.vid) || txt(vdetail && vdetail.series_id);
        if (!id) continue;
        var title = txt(video.title) || txt(video.series_title) || txt(video.book_name) || txt(firstVideo.title);
        var cover = txt(video.cover) || txt(video.series_cover) || txt(video.thumb_url);
        var episodes = num(video.episode_cnt) || vlist.length;
        var vidIndex = num(video.vid_index) || num(firstVideo.vid_index);
        var category = hgLibCategoryOf(video, vdetail);
        var tags = hgLibCategoryTags(video.category_schema);
        if (vdetail) {
            if (txt(vdetail.series_title)) title = txt(vdetail.series_title);
            else if (txt(vdetail.title)) title = txt(vdetail.title);
            if (!cover) cover = txt(vdetail.series_cover) || txt(vdetail.cover);
            if (num(vdetail.episode_cnt) > 0) episodes = num(vdetail.episode_cnt);
            tags = hgLibCategoryTags(vdetail.category_schema);
            if (!category) category = hgLibCategoryOf(vdetail, video);
        }
        if (!title) continue;
        var vid = txt(video.vid) || txt(video.episode_id) || txt(firstVideo.vid) || txt(firstVideo.video_id);
        var badges = [];
        if (vidIndex > 0) badges.push('第' + vidIndex + '集');
        items.push({
            source: SOURCE_ID, id: String(id), item_id: String(id), type: 'series',
            title: title, cover: jpegCover(cover), description: '', episode_count: episodes,
            badges: badges, tags: tags,
            extra: {
                vid: vid, episode_id: vid,
                vid_index: vidIndex, episode_index: vidIndex,
                episode_count: episodes, like_count: num(video.digged_count) || num(video.digg_cnt),
                liked: video.user_digg === undefined ? true : truthy(video.user_digg),
                category: category, is_series: true
            }
        });
    }
    var offset = Math.max(0, num(st.cursor)), next = '';
    if (truthy(data.has_more)) {
        var nextOffset = num(data.next_offset);
        if (nextOffset > offset) next = String(nextOffset);
    }
    var likeTotal = num(data.total) || num(data.count) || 0;
    if (likeTotal < items.length) likeTotal = items.length;
    var likeResult = { items: items, has_more: next !== '', next_cursor: next, total: likeTotal };
    hgCloudCachePut(st.cloudKey, likeResult);
    return ok(likeResult);
}
function libFollowsIssue(st, hostIdx) {
    var count = Math.min(st.limit, 100), extra = { action_channel: '9', offset: '0', count: String(count) };
    if (st.cursor) extra.cursor_str = st.cursor;
    var key = hgCloudKey(st, 'follows', txt(st.cursor) + '|' + String(st.limit));
    st.cloudKey = key;
    if (hostIdx === 0) {
        var cached = hgCloudCacheGet(key);
        if (cached) return ok(cached);
    }
    return hgLibGetStep(st, 'x_lib_follows', HG_PATH_FOLLOW_LIST, extra, hostIdx);
}
function libCursorText(value) {
    if (typeof value === 'string') return value;
    if (isObj(value)) {
        var has = false, k;
        for (k in value) if (Object.prototype.hasOwnProperty.call(value, k)) { has = true; break; }
        if (has) return hgLibJsonBody(value);
    }
    return '';
}
function onLibFollows(st, res) {
    var r = hgLibReadTop(st, res, libFollowsIssue);
    if (r.err) return r.err;
    var top = r.top, data = isObj(top.data) ? top.data : {};
    var rows = isArr(data.mix_data) ? data.mix_data : [], items = [], i, row, seen = {};
    for (i = 0; i < rows.length && items.length < st.limit; i++) {
        row = rows[i];
        if (!isObj(row) || !isObj(row.video)) continue;
        var video = row.video, common = isObj(video.common) ? video.common : {};
        var expand = isObj(video.expand) ? video.expand : {};
        var id = txt(video.video_id) || txt(video.series_id);
        var title = trim(txt(common.title) || txt(video.title));
        if (!id || !title || seen[id]) continue;
        seen[id] = 1;
        items.push({
            source: SOURCE_ID, id: String(id), item_id: String(id), type: 'series',
            title: title, cover: jpegCover(txt(common.cover) || txt(video.cover)),
            description: txt(common.intro), episode_count: num(expand.episode_cnt),
            badges: [], tags: [],
            extra: {
                episode_count: num(expand.episode_cnt),
                vid_index: num(expand.latest_watched_vid_index),
                up_to_date: truthy(expand.has_watched_latest_episode),
                followed: true, is_series: true
            }
        });
    }
    var info = isObj(data.comment_list_info) ? data.comment_list_info : {};
    var next = '';
    if (truthy(info.has_more)) next = libCursorText(info.cursor);
    if (next === st.cursor) next = '';
    var followTotal = num(info.total);
    if (followTotal < items.length) followTotal = items.length;
    var followResult = { items: items, has_more: next !== '', next_cursor: next, total: followTotal };
    hgCloudCachePut(st.cloudKey, followResult);
    return ok(followResult);
}
function libSchemaParam(schema, key) {
    var parts = String(schema).split(/[?&]/), i, eq, name, value;
    for (i = 0; i < parts.length; i++) {
        eq = parts[i].indexOf('=');
        if (eq < 0) continue;
        name = parts[i].slice(0, eq);
        if (name === key) {
            value = parts[i].slice(eq + 1);
            try { return decodeURIComponent(value); } catch (_) { return value; }
        }
    }
    return '';
}
function libReservationItem(row, online) {
    if (!isObj(row)) return null;
    var sub = isObj(row.subscribe_data) ? row.subscribe_data : null;
    var id = txt(row.item_id);
    if (online && sub) {
        var sid = txt(sub.series_id);
        if (sid) id = sid;
    } else if (txt(row.schema)) {
        var book = libSchemaParam(txt(row.schema), 'book_id');
        if (book) id = book.split(',')[0];
    }
    if (!id) return null;
    var title = txt(row.name), cover = txt(row.cover);
    var extra = {
        is_series: true, is_online: !!online, reserve_id: txt(row.item_id),
        category: hgLibCategoryOf(row, sub)
    };
    if (sub) {
        if (txt(sub.title)) title = txt(sub.title);
        if (txt(sub.cover)) cover = txt(sub.cover);
        if (txt(sub.vid)) extra.vid = txt(sub.vid);
        if (sub.episode_cnt !== undefined) extra.episode_count = num(sub.episode_cnt);
    }
    if (txt(row.sub_info)) extra.sub_info = txt(row.sub_info);
    var resStatus = hgApplyStatus(extra, sub, row);
    return {
        source: SOURCE_ID, id: String(id), item_id: String(id), type: 'series',
        title: title, cover: jpegCover(cover), description: '',
        episode_count: num(extra.episode_count), badges: resStatus ? [resStatus] : [], tags: [],
        extra: extra
    };
}
function libReservationsIssue(st, hostIdx) {
    var rawCursor = String(st.cursor || ''), cur = rawCursor, online, offset = 0, sess = '';
    var count = Math.min(st.limit, 100);
    var hasOnlinePrefix = cur.indexOf('o:') === 0;
    if (hasOnlinePrefix) cur = cur.slice(2);
    var pipe = cur.indexOf('|');
    if (pipe >= 0) { sess = cur.slice(pipe + 1); cur = cur.slice(0, pipe); }
    offset = Math.max(0, num(cur));
    if (st.resOnlineArg !== null && st.resOnlineArg !== undefined) online = !!st.resOnlineArg;
    else online = hasOnlinePrefix;
    st.resOnline = online; st.resOffset = offset; st.resCount = count; st.resSession = sess;
    var key = hgCloudKey(st, 'reservations',
        (online ? '1' : '0') + '|' + String(offset) + '|' + String(count) + '|' + sess + '|' +
        (st.resOnlineArg === null || st.resOnlineArg === undefined ? 'all' : 'state'));
    st.cloudKey = key;
    if (hostIdx === 0) {
        var cached = hgCloudCacheGet(key);
        if (cached) return ok(cached);
    }
    var params = {
        need_calendar_schema: 'false', tab_type: '13', offset: String(offset),
        subscribe_offset: '0', limit: String(count), is_online: online ? 'true' : 'false',
        subscribe_order_type: '0', swipe_type: '0'
    };
    if (sess) params.session_id = sess;
    return hgLibGetStep(st, 'x_lib_res', HG_PATH_SUBSCRIBE_LIST, params, hostIdx);
}
function onLibReservations(st, res) {
    var r = hgLibReadTop(st, res, libReservationsIssue);
    if (r.err) return r.err;
    var top = r.top, data = isObj(top.data) ? top.data : {};
    var rows = isArr(data.subscribe_items) ? data.subscribe_items : [], items = [], i;
    for (i = 0; i < rows.length; i++) {
        var item = libReservationItem(rows[i], st.resOnline);
        if (item) items.push(item);
    }
    var nextOffset = num(data.next_offset), hasMore = truthy(data.has_more);
    if (hasMore && nextOffset <= st.resOffset && rows.length) nextOffset = st.resOffset + rows.length;
    var more = hasMore && nextOffset > st.resOffset;
    var session = txt(data.session_id) || st.resSession || '';
    var tail = more ? String(nextOffset) + (session ? '|' + session : '') : '';
    var next = '';
    if (st.resOnlineArg !== null && st.resOnlineArg !== undefined) {
        next = more ? tail : '';
    } else if (!st.resOnline) {
        next = more ? tail : 'o:0';
    } else {
        next = more ? 'o:' + tail : '';
    }
    var total = st.resOnline ? num(data.online_total_count) : num(data.offline_total_count);
    if (total < items.length) total = items.length;
    var resResult = { items: items, has_more: next !== '', next_cursor: next, total: total };
    hgCloudCachePut(st.cloudKey, resResult);
    return ok(resResult);
}
function libFavoriteIssue(st, hostIdx) {
    var now = (new Date()).getTime();
    var body = {
        is_cancelled: !st.on,
        shark_extra: {
            enter_from: 'MainFragmentActivity', inactive_type: '0',
            is_active_behavior: 'true', page_list: 'MainFragmentActivity', previous_page: ''
        },
        update_bookshelf_video_list: [{
            book_id: st.itemId, book_type: 2, modify_time: now,
            video_shelf_operate_type: st.on ? 0 : 1
        }]
    };
    return hgLibPostStep(st, 'x_lib_fav_set', HG_PATH_SHELF_UPDATE, body, hostIdx);
}
function libActionParams() {
    return {
        enter_from: 'MainFragmentActivity', page_list: 'MainFragmentActivity', previous_page: ''
    };
}
function libFollowIssue(st, hostIdx) {
    var body = {
        action_type: st.on ? 34 : 35,
        business_param: {
            book_id: 0, has_aigc_content: false, modify_count: 0,
            shark_param: libActionParams()
        },
        object_id: st.itemId, object_type: 10
    };
    return hgLibPostStep(st, 'x_lib_follow_set', HG_PATH_ARTICLE_ACTION, body, hostIdx);
}
function libReserveIssue(st, hostIdx) {
    var body = {
        item_id: hgLibRawNum(st.itemId), item_type: 1, op_type: st.on ? 1 : 2,
        shark_param: {
            enter_from: 'BulletActivity', page_list: 'MainFragmentActivity,BulletActivity',
            previous_page: 'MainFragmentActivity'
        },
        wish_list_all_del: 0
    };
    return hgLibPostStep(st, 'x_lib_res_set', HG_PATH_UNCOVER_SUB, body, hostIdx);
}
function libReserveDeleteIssue(st, hostIdx) {
    var body = {
        item_id: st.resIds, all_select: false, not_del_item_id: [],
        is_online: !!st.resOnline, tab_type: 13
    };
    return hgLibPostStep(st, 'x_lib_res_del', HG_PATH_SUBSCRIBE_DELETE, body, hostIdx);
}
function libLikeDetailIssue(st, hostIdx, legacy) {
    var p = hgBaseParams(st.d);
    p._rticket = String((new Date()).getTime());
    if (legacy) {
        p.series_id = st.itemId;
        return signedStep(st, HG_PATH_DETAIL_V1, p, HG_READ_HOSTS, hostIdx, 'x_lib_like_detail', HG_PROFILE_LEGACY);
    }
    p.video_series_id = st.itemId; p.vs_id_type = '1';
    return signedStep(st, HG_PATH_DETAIL_V2, p, HG_READ_HOSTS, hostIdx, 'x_lib_like_detail', HG_PROFILE_LEGACY);
}
function libLikePostIssue(st, hostIdx) {
    var body = {
        action_category: 1, action_reason_remark: 'like_click',
        action_type: st.liked ? 3 : 4,
        business_param: {
            book_id: 0, has_aigc_content: false, modify_count: 0,
            shark_param: libActionParams(), video_id: st.itemId
        },
        object_id: st.episodeId, object_type: 6
    };
    return hgLibPostStep(st, 'x_lib_like', HG_PATH_ARTICLE_ACTION, body, hostIdx);
}
function libLikeStart(st) {
    if (!st.episodeId) return libLikeDetailIssue(st, 0, false);
    return libLikePostIssue(st, 0);
}
function onLibLikeDetail(st, res) {
    if (res.status === 401 || res.status === 403) return fail('unauthorized', '请先登录');
    var top = null, video = null;
    if (res.status === 200 || res.status === 0) {
        top = parseEnvelope(res.body);
        if (top && envCode(top) === 0 && isObj(top.data) && isObj(top.data.video_data)) video = top.data.video_data;
    }
    if (!video) {
        if (!st.likeDetailLegacy) {
            st.likeDetailLegacy = true;
            return libLikeDetailIssue(st, 0, true);
        }
        if ((st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) {
            return libLikeDetailIssue(st, (st.hostIdx || 0) + 1, false);
        }
        return fail('not_found', 'item not found');
    }
    var vid = hgLibFirstVid(video);
    if (!vid) return fail('not_found', 'episode not found');
    st.episodeId = vid;
    return libLikePostIssue(st, 0);
}
function onLibLike(st, res) {
    if (res.status === 401 || res.status === 403) return fail('unauthorized', '请先登录');
    if (res.status !== 200 && res.status !== 0) {
        if ((st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) return libLikePostIssue(st, (st.hostIdx || 0) + 1);
        return fail('upstream', 'source request failed');
    }
    var top = parseEnvelope(res.body);
    if (!top) {
        if ((st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) return libLikePostIssue(st, (st.hostIdx || 0) + 1);
        return fail('upstream', 'invalid source response');
    }
    var code = envCode(top);
    if (code !== 0) {
        var text = hgLibErrText(top);
        if (code === '103007' && (text.indexOf('same') >= 0 || text.indexOf('not exist') >= 0)) {
            return ok({ item_id: st.itemId, episode_id: st.episodeId, liked: st.liked });
        }
        if (code === '103008' && (st.likeRetries || 0) < 2) {
            st.likeRetries = (st.likeRetries || 0) + 1;
            return libLikePostIssue(st, st.hostIdx || 0);
        }
        if (code === '110001' && (st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) {
            return libLikePostIssue(st, (st.hostIdx || 0) + 1);
        }
        return hgLibFailCode(code, top);
    }
    return ok({ item_id: st.itemId, episode_id: st.episodeId, liked: st.liked });
}
function onLibWrite(st, res, reissue) {
    if (res.status === 401 || res.status === 403) return fail('unauthorized', '请先登录');
    if (res.status !== 200 && res.status !== 0) {
        if ((st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) return reissue(st, (st.hostIdx || 0) + 1);
        return fail('upstream', 'source request failed');
    }
    var top = parseEnvelope(res.body);
    if (!top) {
        if ((st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) return reissue(st, (st.hostIdx || 0) + 1);
        return fail('upstream', 'invalid source response');
    }
    var code = envCode(top);
    if (code !== 0) {
        if (code === '110001' && (st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) {
            return reissue(st, (st.hostIdx || 0) + 1);
        }
        if (String(code) === '100' && st.op === 'progress') {
            hgProgressCooldown(top, st);
            return ok({ saved: false, cooling: true });
        }
        return hgLibFailCode(code, top);
    }
    if (st.op === 'progress' && isObj(top.data) && isArr(top.data.update_fail_datas) &&
        top.data.update_fail_datas.length) {
        return fail('upstream', '云端拒绝了这次进度上报');
    }
    if (st.op === 'favorite') return ok({ item_id: st.itemId, favorite: st.on });
    if (st.op === 'follow') return ok({ item_id: st.itemId, followed: st.on });
    if (st.op === 'reserve') return ok({ item_id: st.itemId, reserve: st.on });
    if (st.op === 'reserve_delete') return ok({ item_ids: st.resIds, online: !!st.resOnline });
    if (st.op === 'progress') return ok({ saved: true });
    return ok({ ok: true });
}
function libProgressUpIssue(st, hostIdx) {
    var now = (new Date()).getTime();
    var posMs = st.prog.pos * 1000, durMs = st.prog.dur * 1000;
    var rate = durMs > 0 ? String(Math.min(posMs / durMs, 1).toFixed(4)) : '0';
    var body = {
        books: [{
            book_id: st.itemId, book_id_str: st.itemId, item_id: st.episodeId,
            book_type: st.prog.bookType || 2, vid_index: st.prog.index,
            current_play_time: posMs, current_total_time: durMs,
            episode_count: st.prog.episodeCount || 0,
            progress_rate: rate, player_cumulative_total_duration: posMs,
            read_timestamp_ms: now, is_listen_mode: false,
            effective_consumption_status: 1
        }],
        write_mode: 1
    };
    return hgLibPostStep(st, 'x_lib_prog_up', HG_PATH_PROGRESS_UPLOAD, body, hostIdx);
}
function libProgressHistIssue(st, hostIdx) {
    var now = (new Date()).getTime(), posMs = st.prog.pos * 1000, durMs = st.prog.dur * 1000;
    var body = {
        update_datas: [{
            book_id: hgLibRawNum(st.itemId), book_id_str: st.itemId,
            book_type: st.prog.bookType || 2, vid_index: st.prog.index, chapter_index: st.prog.index,
            current_play_position: posMs, digged_count: 0, duration: durMs,
            episode_cnt: st.prog.episodeCount || 0,
            effective_consumption_status: 1, genre_type: 2150,
            is_delete: false, is_interactive_game: false, is_listen_mode: false, is_multi_season: 0,
            meet_guide_comment_tag: false, origin_novel_book_id: 0,
            player_accumulate_total_time: posMs, read_timestamp_ms: now, recent_reads: 0,
            retain_video_play_time: 0, season_index: 0, series_play_cnt: 0, tone_id: 0,
            update_timestamp_ms: 0, use_soft_delete: false, user_digg: false,
            user_playlet_comment_flag: false, vid: hgLibRawNum(st.episodeId)
        }]
    };
    return hgLibPostStep(st, 'x_lib_prog_hist', HG_PATH_HISTORY_UPDATE, body, hostIdx);
}
function onLibProgressUp(st, res) {
    if (res.status === 401 || res.status === 403) return fail('unauthorized', '请先登录');
    if (res.status !== 200 && res.status !== 0) {
        if ((st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) return libProgressUpIssue(st, (st.hostIdx || 0) + 1);
        return fail('upstream', 'source request failed');
    }
    var top = parseEnvelope(res.body);
    if (!top) {
        if ((st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) return libProgressUpIssue(st, (st.hostIdx || 0) + 1);
        return fail('upstream', 'invalid source response');
    }
    var code = envCode(top);
    if (code !== 0) {
        if (code === '110001' && (st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) {
            return libProgressUpIssue(st, (st.hostIdx || 0) + 1);
        }
        if (String(code) === '100') { hgProgressCooldown(top, st); return ok({ saved: false, cooling: true }); }
        return hgLibFailCode(code, top);
    }
    return libProgressHistIssue(st, 0);
}
function libStatsIssue(st, hostIdx) {
    var id = st.statIds[st.statIdx];
    var p = hgBaseParams(st.d);
    p._rticket = String((new Date()).getTime());
    p.video_series_id = id; p.vs_id_type = '1';
    return signedStep(st, HG_PATH_DETAIL_V2, p, HG_READ_HOSTS, hostIdx, 'x_lib_stats', HG_PROFILE_LEGACY);
}
function onLibStats(st, res) {
    var id = st.statIds[st.statIdx];
    var retry = function () {
        if ((st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) return libStatsIssue(st, (st.hostIdx || 0) + 1);
        st.statOut[id] = { error: 'source request failed' };
        st.statIdx++;
        st.hostIdx = 0;
        return st.statIdx < st.statIds.length ? libStatsIssue(st, 0) : ok({ stats: st.statOut });
    };
    if (res.status === 401 || res.status === 403) return fail('unauthorized', '请先登录');
    if (res.status !== 200 && res.status !== 0) return retry();
    var top = parseEnvelope(res.body);
    if (!top) return retry();
    var code = envCode(top);
    if (code !== 0) {
        if (code === '110001') return retry();
        st.statOut[id] = { error: mapCode(code).message || 'source request failed' };
        st.statIdx++;
        st.hostIdx = 0;
        return st.statIdx < st.statIds.length ? libStatsIssue(st, 0) : ok({ stats: st.statOut });
    }
    var data = isObj(top.data) ? top.data : {};
    var video = isObj(data.video_data) ? data.video_data : null;
    if (!video) {
        st.statOut[id] = { error: 'item not found' };
    } else {
        var out = {
            episode_cnt: num(video.episode_cnt), play_count: num(video.series_play_cnt),
            follow_count: num(video.followed_cnt), like_count: num(video.digg_cnt),
            season_index: num(video.season_index), multi_season: truthy(video.is_multi_season),
            status: num(video.series_status), categories: hgLibCategoryTags(video.category_schema),
            liked: truthy(video.has_digg)
        };
        if (video.favorite_count !== undefined) out.favorite_count = num(video.favorite_count);
        var list = isArr(video.video_list) ? video.video_list : [], i, row, matched = false;
        for (i = 0; i < list.length; i++) {
            row = list[i];
            if (!isObj(row)) continue;
            if (st.statVid && txt(row.vid) !== st.statVid) continue;
            matched = true;
            out.episode_index = num(row.vid_index);
            out.like_count = num(row.digged_count);
            out.comment_count = num(row.comment_count);
            out.duration_sec = num(row.duration);
            out.cover = jpegCover(txt(row.episode_cover) || txt(row.cover));
            out.liked = truthy(row.user_digg);
            break;
        }
        if (!matched && !out.comment_count) out.comment_count = num(video.comment_count);
        st.statOut[id] = out;
    }
    st.statIdx++;
    st.hostIdx = 0;
    return st.statIdx < st.statIds.length ? libStatsIssue(st, 0) : ok({ stats: st.statOut });
}
function hgStartExt(st) {
    var a = st.args, op = st.op;
    if (op === 'feed' || op === 'hero') {
        if (op === 'hero') { st.channel = '推荐'; st.feedCur = null; }
        else {
            if (a.channel !== undefined && a.channel !== null && typeof a.channel !== 'string') return fail('bad_request', 'invalid channel');
            if (!validCursor(a.cursor === undefined ? '' : a.cursor, 2048)) return fail('bad_request', 'invalid cursor');
            st.channel = trim(txt(a.channel));
            st.feedCur = null;
            if (a.cursor) {
                try { st.feedCur = hgDecCursor('d1.', a.cursor); } catch (_) { return fail('bad_request', 'invalid cursor'); }
                if (!st.feedCur.cell) return fail('bad_request', 'invalid cursor');
            }
        }
    } else if (op === 'suggest') {
        if (!validText(a.q, 256)) return fail('bad_request', 'invalid search query');
        st.q = trim(a.q);
    } else if (op === 'rank' || op === 'rank_meta') {
        if (a.type !== undefined && a.type !== null && typeof a.type !== 'string') return fail('bad_request', 'invalid rank type');
        if (a.sub !== undefined && a.sub !== null && typeof a.sub !== 'string') return fail('bad_request', 'invalid rank sub');
        if (a.panel !== undefined && a.panel !== null && typeof a.panel !== 'string') return fail('bad_request', 'invalid rank panel');
        if (op === 'rank_meta') {
            st.rankType = trim(txt(a.type));
            st.rankSub = trim(txt(a.sub));
            st.rankPanel = trim(txt(a.panel));
        } else {
            if (!validCursor(a.cursor === undefined ? '' : a.cursor, 16384)) return fail('bad_request', 'invalid cursor');
            var panelGiven = a.panel !== undefined && a.panel !== null;
            st.rankPanel = panelGiven ? trim(txt(a.panel)) : '';
            st.rankCur = { o: 0, s: '', seen: [], pnl: st.rankPanel };
            if (a.cursor) {
                try { st.rankCur = hgDecCursor('s1.', a.cursor); } catch (_) { return fail('bad_request', 'invalid cursor'); }
                var cursorPanel = st.rankCur.pnl !== undefined ? trim(txt(st.rankCur.pnl)) : '';
                if (st.rankCur.c !== undefined) {
                    var na = {};
                    for (var ak in a) if (Object.prototype.hasOwnProperty.call(a, ak)) na[ak] = a[ak];
                    na.type = st.rankCur.c || a.type; na.sub = st.rankCur.b || a.sub;
                    na.panel = panelGiven ? trim(txt(a.panel)) : cursorPanel;
                    st.args = na;
                }
                st.rankPanel = panelGiven ? trim(txt(a.panel)) : cursorPanel;
                if (!isArr(st.rankCur.seen)) st.rankCur.seen = [];
            }
        }
    } else if (op === 'new' || op === 'calendar') {
        if (!validCursor(a.cursor === undefined ? '' : a.cursor, 16384)) return fail('bad_request', 'invalid cursor');
        if (op === 'calendar' && a.date !== undefined && typeof a.date !== 'string') return fail('bad_request', 'invalid date');
        if (op === 'new' && a.gender !== undefined && a.gender !== null && typeof a.gender !== 'string' && typeof a.gender !== 'number') return fail('bad_request', 'invalid gender');
        if (op === 'new') {
            st.newCur = { o: 0, s: '', seen: [] };
            if (a.cursor) {
                try { st.newCur = hgDecCursor('s1.', a.cursor); } catch (_) { return fail('bad_request', 'invalid cursor'); }
                if (!isArr(st.newCur.seen)) st.newCur.seen = [];
            }
        } else {
            var calDate = calendarDate(a.date);
            if (trim(txt(a.date)) && !calDate) return fail('bad_request', 'invalid date');
            st.calCur = { o: 0, s: '', d: calDate, seen: [] };
            if (a.cursor) {
                try { st.calCur = hgDecCursor('s1.', a.cursor); } catch (_) { return fail('bad_request', 'invalid cursor'); }
                if (!isArr(st.calCur.seen)) st.calCur.seen = [];
                if (!st.calCur.d) st.calCur.d = calDate;
            }
        }
    } else if (op === 'category' || op === 'category_meta') {
        if (op === 'category_meta') {
            if (a.tag !== undefined && a.tag !== null && typeof a.tag !== 'string') return fail('bad_request', 'invalid tag');
        } else {
            if (a.params !== undefined && a.params !== null && !isObj(a.params)) return fail('bad_request', 'invalid category filters');
            if (!validCursor(a.cursor === undefined ? '' : a.cursor, 16384)) return fail('bad_request', 'invalid cursor');
            st.catCur = { o: 0, s: '', seen: [], sel: categorySelects(st.args) };
            if (a.cursor) {
                try {
                    var cc = hgDecCursor('s1.', a.cursor);
                    st.catCur = { o: num(cc.o), s: txt(cc.s), seen: isArr(cc.seen) ? cc.seen : [], sel: isObj(cc.sel) ? cc.sel : categorySelects(st.args) };
                } catch (_) { return fail('bad_request', 'invalid cursor'); }
            }
        }
    } else if (op === 'album' || op === 'related') {
        if (!validText(a.item_id, 128)) return fail('bad_request', 'invalid item ID');
        st.itemId = a.item_id; st.planSession = uuid4();
    } else if (op === 'hot_search') {
        st.planSession = uuid4();
    } else if (op === 'person' || op === 'person_works') {
        var uid = a.user_id !== undefined ? a.user_id : (a.item_id !== undefined ? a.item_id : a.id);
        if (!validText(uid, 128)) return fail('bad_request', 'invalid person ID');
        st.userId = String(uid);
        if (op === 'person_works') {
            if (!validCursor(a.cursor === undefined ? '' : a.cursor, 1024)) return fail('bad_request', 'invalid cursor');
            st.personCur = { c: '', t: -1, s: -1 };
            if (a.cursor) {
                try {
                    var pc = hgDecCursor('p1.', a.cursor);
                    if (txt(pc.u) !== st.userId) return fail('bad_request', 'invalid cursor');
                    st.personCur = { c: txt(pc.c), t: num(pc.t), s: num(pc.s) };
                    if (st.personCur.t < 0) return fail('bad_request', 'invalid cursor');
                } catch (_) { return fail('bad_request', 'invalid cursor'); }
            }
        }
    } else if (op === 'share') {
        if (!validText(a.item_id, 128)) return fail('bad_request', 'invalid item ID');
        if (a.episode_id !== undefined && a.episode_id !== null && a.episode_id !== '' && !validText(a.episode_id, 128))
            return fail('bad_request', 'invalid episode ID');
        st.shareItem = String(a.item_id);
        st.shareEpisode = a.episode_id === undefined || a.episode_id === null ? '' : String(a.episode_id);
        st.hostIdx = 0;
    } else if (op === 'comment_add' || op === 'comment_reply' || op === 'danmaku_send') {
        if (!validText(a.item_id, 128)) return fail('bad_request', 'invalid item ID');
        var cep = a.episode_id === undefined || a.episode_id === null ? '' : String(a.episode_id);
        if (cep && !validText(cep, 128)) return fail('bad_request', 'invalid episode ID');
        var ckind = op === 'danmaku_send' ? 'danmaku' : trim(txt(a.kind)).toLowerCase();
        var ctype = commentTypeOf(ckind, !!cep);
        if (ctype === 20 && !cep) return fail('bad_request', 'episode ID required for danmaku');
        var creply = '';
        if (op === 'comment_reply') {
            if (!validText(a.comment_id, 128)) return fail('bad_request', 'invalid comment ID');
            creply = String(a.comment_id);
        } else if (a.reply_to !== undefined && a.reply_to !== null && a.reply_to !== '') {
            if (!validText(a.reply_to, 128)) return fail('bad_request', 'invalid comment ID');
            creply = String(a.reply_to);
        }
        var ctext = trim(txt(a.text));
        if (!ctext) return fail('bad_request', '内容不能为空');
        var cmax = ctype === 20 ? 100 : 5000;
        if (ctext.length > cmax) return fail('bad_request', ctype === 20 ? '弹幕最多 100 个字' : '评论内容过长');
        var coff = num(a.offset_sec);
        if (!isFinite(coff) || coff < 0) coff = 0;
        if (coff > 86400) coff = 86400;
        st.itemId = String(a.item_id); st.episodeId = cep;
        st.commentKind = ckind || 'comment'; st.commentType = ctype;
        st.commentText = ctext; st.commentOffset = coff; st.commentReply = creply;
        st.hostIdx = 0;
        if (!st.auth) return fail('unauthorized', '请先登录');
    } else if (op === 'comment_delete') {
        if (!validText(a.comment_id, 128)) return fail('bad_request', 'invalid comment ID');
        st.commentId = String(a.comment_id);
        st.commentKind = trim(txt(a.kind)).toLowerCase() || 'comment';
        if (!st.auth) return fail('unauthorized', '请先登录');
    } else if (op === 'comment_like') {
        if (!validText(a.comment_id, 128)) return fail('bad_request', 'invalid comment ID');
        var cliItem = a.item_id === undefined || a.item_id === null ? '' : String(a.item_id);
        var cliEp = a.episode_id === undefined || a.episode_id === null ? '' : String(a.episode_id);
        if (cliItem && !validText(cliItem, 128)) return fail('bad_request', 'invalid item ID');
        if (cliEp && !validText(cliEp, 128)) return fail('bad_request', 'invalid episode ID');
        if (!cliItem && !cliEp) return fail('bad_request', 'invalid comment group');
        st.commentId = String(a.comment_id); st.itemId = cliItem; st.episodeId = cliEp;
        st.commentKind = trim(txt(a.kind)).toLowerCase() || 'comment';
        st.commentType = commentTypeOf(st.commentKind, !!cliEp);
        st.liked = a.liked === undefined || a.liked === null ? true : truthy(a.liked);
        if (!st.auth) return fail('unauthorized', '请先登录');
    } else if (op === 'report_comment') {
        if (!validText(a.comment_id, 128)) return fail('bad_request', 'invalid comment ID');
        st.commentId = String(a.comment_id);
        var rtype = num(a.comment_type);
        if (!rtype) rtype = commentTypeOf(txt(a.kind) || 'comment', true);
        st.commentType = rtype;
        st.reasonId = trim(txt(a.reason_id)) || '1';
        st.reason = trim(txt(a.reason)) || '违规内容';
        st.reasonType = num(a.reason_type) || 0;
        if (!st.auth) return fail('unauthorized', '请先登录');
    } else if (op === 'emoticons') {
        var es = num(a.search_type);
        if (es < 1 || es > 4) es = 2;
        var ec = num(a.count);
        if (ec < 1 || ec > 100) ec = 50;
        var eo = num(a.offset);
        if (!isFinite(eo) || eo < 0) eo = 0;
        st.emoSearch = es; st.emoKeyword = trim(txt(a.keyword));
        st.emoCount = ec; st.emoOffset = eo; st.hostIdx = 0;
        if (!st.auth) return fail('unauthorized', '登录后可使用表情');
    } else if (op === 'upload_picture') {
        if (!st.auth) return fail('unauthorized', '请先登录再上传图片');
        var upData = trim(txt(a.data_base64));
        if (!upData || upData.length > 2 * 1024 * 1024 || upData.length % 4 === 1 ||
            !/^[A-Za-z0-9+/=\r\n]+$/.test(upData)) {
            return fail('bad_request', '图片为空或过大');
        }
        var upName = txt(a.filename).replace(/[^A-Za-z0-9._-]/g, '') || 'comment.png';
        if (upName.length > 80) upName = upName.slice(upName.length - 80);
        st.uploadName = upName; st.uploadData = upData; st.hostIdx = 0;
    } else if (op === 'account') {
        st.accV1 = false;
        st.hostIdx = 0;
        if (!st.auth || (!st.auth.cookie && !st.auth.token)) return ok({ logged_in: false });
    } else if (op === 'related_works') {
        if (!validText(a.item_id, 128)) return fail('bad_request', 'invalid item ID');
        st.itemId = a.item_id;
        st.planSession = uuid4();
        var rwExtra = isObj(a.extra) ? a.extra : {};
        var rwNovelRaw = isObj(rwExtra.related_novel) ? rwExtra.related_novel : a.related_novel;
        var rwNovel = isObj(rwNovelRaw) ? rwNormNovel(rwNovelRaw) : null;
        var rwTags = hgFlatTags(a.tags);
        var rwCategory = trim(txt(rwExtra.category || a.category));
        var rwCt = num(rwExtra.content_type || a.content_type);
        var rwCur = {
            source: SOURCE_ID, id: st.itemId, item_id: st.itemId, type: 'series',
            title: trim(txt(a.title)).slice(0, 256), cover: jpegCover(txt(a.cover)),
            description: txt(a.description), episode_count: num(a.episode_count),
            badges: [], tags: rwTags, extra: {}
        };
        if (rwCategory) rwCur.category = rwCategory;
        if (rwCt) rwCur.extra.content_type = rwCt;
        st.rw = {
            novel: rwNovel, current: rwCur, albumItems: [], recItems: [], searchHits: [],
            comicHits: [], discoverItems: [], relHits: [], searchQuery: '', comicQuery: '', isComic: false,
            recGeneric: false, matchKeys: [], novelKeys: [], searchDone: false, comicSearchDone: false,
            relSearchDone: false, discoverDone: false, hostIdx: 0,
            albumFallbackTried: false, albumFallbackId: '',
            hyStarted: false, hydrateDone: false, hyIds: [], hyIdx: 0, hyBatch: [], hyBy: {},
            fast: truthy(a.__parallel), cacheKey: ''
        };
        rwSetCacheKey(st);
        st.rw.initialCacheKey = st.rw.cacheKey;
        var rwCached = hgRwCacheGet(st.rw.cacheKey);
        if (rwCached) return ok(rwCached);
        // Detail is only needed when the caller could not pass a title. Novel ID
        // can be recovered from hydrated adaptations, so do not refetch detail
        // just for that (matching MyDouyin's ResolveRelated).
        st.rwDetail = !rwCur.title;
    } else if (op === 'favorites' || op === 'history' || op === 'likes' || op === 'follows' || op === 'reservations') {
        var lcur = a.cursor === undefined ? '' : a.cursor;
        if (!validCursor(lcur, 4096)) return fail('bad_request', 'invalid cursor');
        if ((op === 'favorites' || op === 'likes') && lcur !== '' && !/^[0-9]{1,9}$/.test(lcur)) {
            return fail('bad_request', 'invalid cursor');
        }
        st.cursor = lcur;
        var llim = num(a.limit);
        if (llim < 1 || llim > 100) llim = 20;
        st.limit = llim;
        if (op === 'reservations') st.resOnlineArg = typeof a.online === 'boolean' ? a.online : null;
        st.hostIdx = 0;
        if (!st.auth) return fail('unauthorized', '请先登录');
        if (op === 'history') {
            var hcur;
            try { hcur = libHistoryDecodeCursor(lcur); } catch (_) { return fail('bad_request', 'invalid cursor'); }
            st.histOffsets = hcur.o;
            st.histDone = hcur.d;
            st.histIndex = 0;
            st.histReqType = 2;
            st.histReqOffset = 0;
            st.histItems = [];
            st.histSeen = {};
            st.histTotals = [0, 0, 0];
            st.histHostIdx = 0;
        }
    } else if (op === 'like') {
        if (!validText(a.item_id, 128)) return fail('bad_request', 'invalid item ID');
        if (a.episode_id !== undefined && a.episode_id !== null && a.episode_id !== '' && !validText(a.episode_id, 128)) return fail('bad_request', 'invalid episode ID');
        st.itemId = a.item_id; st.episodeId = txt(a.episode_id);
        st.liked = a.liked === undefined || a.liked === null ? true : truthy(a.liked);
        st.likeRetries = 0; st.likeDetailLegacy = false;
        st.hostIdx = 0;
        if (!st.auth) return fail('unauthorized', '请先登录');
        hgCloudCacheClear('likes|');
    } else if (op === 'favorite' || op === 'follow' || op === 'reserve') {
        if (!validText(a.item_id, 128)) return fail('bad_request', 'invalid item ID');
        st.itemId = a.item_id;
        var lflag = op === 'favorite' ? a.favorite : (op === 'follow' ? a.followed : a.reserve);
        st.on = lflag === undefined || lflag === null ? true : truthy(lflag);
        st.hostIdx = 0;
        if (!st.auth) return fail('unauthorized', '请先登录');
        if (op === 'favorite') hgCloudCacheClear('favorites|');
        else if (op === 'follow') hgCloudCacheClear('follows|');
        else hgCloudCacheClear('reservations|');
    } else if (op === 'reserve_delete') {
        if (!isArr(a.item_ids) || !a.item_ids.length || a.item_ids.length > 50) return fail('bad_request', 'invalid reservation IDs');
        var lrids = [], lri;
        for (lri = 0; lri < a.item_ids.length; lri++) {
            if (!validText(a.item_ids[lri], 128)) return fail('bad_request', 'invalid reservation ID');
            lrids.push(a.item_ids[lri]);
        }
        st.resIds = lrids; st.resOnline = truthy(a.online);
        st.hostIdx = 0;
        if (!st.auth) return fail('unauthorized', '请先登录');
        hgCloudCacheClear('reservations');
    } else if (op === 'progress') {
        if (!validText(a.item_id, 128) || !validText(a.episode_id, 128)) return fail('bad_request', 'invalid progress item');
        var lpidx = num(a.episode_index), lppos = num(a.position_sec), lpdur = num(a.duration_sec);
        if (lpidx < 0 || lppos < 0 || lpdur < 0) return fail('bad_request', 'invalid progress values');
        st.itemId = a.item_id; st.episodeId = a.episode_id;
        // Clients pass a 0-based episode index; the cloud stores 1-based vid_index.
        st.prog = { index: lpidx + 1, pos: lppos, dur: lpdur };
        st.hostIdx = 0;
        if (!st.auth) return ok({ saved: false });
        if (hgProgressCooling(st)) return ok({ saved: false, cooling: true });
        hgCloudCacheClear('history|');
    } else if (op === 'stats') {
        var lsids = isArr(a.ids) ? a.ids : (a.item_id ? [a.item_id] : []);
        if (!lsids.length || lsids.length > 4) return fail('bad_request', 'invalid stats IDs');
        var lclean = [], lsi;
        for (lsi = 0; lsi < lsids.length; lsi++) {
            if (!validText(lsids[lsi], 128)) return fail('bad_request', 'invalid stats ID');
            lclean.push(lsids[lsi]);
        }
        st.statIds = lclean; st.statVid = txt(a.vid); st.statOut = {}; st.statIdx = 0; st.hostIdx = 0;
    } else if (op === 'comments' || op === 'comments_reply' || op === 'danmaku') {
        if (!validText(a.item_id, 128)) return fail('bad_request', 'invalid item ID');
        if (a.episode_id !== undefined && a.episode_id !== null && typeof a.episode_id !== 'string') return fail('bad_request', 'invalid episode ID');
        if (a.episode_id && !validText(a.episode_id, 128)) return fail('bad_request', 'invalid episode ID');
        st.itemId = a.item_id; st.episodeId = txt(a.episode_id);
        if (op === 'danmaku' && !st.episodeId) return fail('bad_request', 'episode ID required for danmaku');
        if (op === 'comments_reply') {
            if (!validText(a.comment_id, 128)) return fail('bad_request', 'invalid comment ID');
            st.commentId = a.comment_id;
        }
        if (op === 'danmaku') {
            var dur = floatOf(a.duration_sec), off = floatOf(a.offset_sec);
            if (!isFinite(dur) || !isFinite(off) || dur < 0 || off < 0) return fail('bad_request', 'invalid danmaku position');
            var durMs = dur > 0 ? Math.min(Math.round(dur * 1000), 86400000) : 3600000;
            var offMs = Math.min(Math.round(off * 1000), durMs);
            st.dmCur = { e: st.episodeId, d: durMs, t: offMs, n: '' }; st.dmItems = []; st.dmPages = 0; st.dmSeen = {};
            if (a.cursor) {
                try {
                    var dc = hgDecCursor('m1.', a.cursor);
                    var curD = num(dc.d), curT = num(dc.t), curN = txt(dc.n);
                    if (txt(dc.e) !== st.episodeId || !isFinite(curD) || curD <= 0 || curD > 86400000 ||
                        !isFinite(curT) || curT < 0 || curT >= curD || !curN || curN.length > 4096) {
                        return fail('bad_request', 'invalid cursor');
                    }
                    st.dmCur = { e: st.episodeId, d: curD, t: curT, n: curN }; st.dmItems = []; st.dmPages = 0; st.dmSeen = {};
                } catch (_) { return fail('bad_request', 'invalid cursor'); }
            }
        } else if (!validCursor(a.cursor === undefined ? '' : a.cursor, 4096)) return fail('bad_request', 'invalid cursor');
    }
    return null;
}
function hgIssueExt(st) {
    if (st.op === 'feed' || st.op === 'hero') return feedIssue(st, 0);
    if (st.op === 'suggest') return issueSuggest(st, 0);
    if (st.op === 'rank') return shortRankIssue(st, 0, false);
    if (st.op === 'rank_meta' || st.op === 'category_meta') {
        st.metaCacheKey = hgMetaKey(st);
        var cachedMeta = hgMetaCacheGet(st.metaCacheKey);
        if (cachedMeta) return ok(cachedMeta);
        return st.op === 'rank_meta' ? shortRankIssue(st, 0, true) : categoryIssue(st, 0, true);
    }
    if (st.op === 'new') return newReleaseIssue(st, 0, false);
    if (st.op === 'calendar') return newReleaseIssue(st, 0, true);
    if (st.op === 'category') return categoryIssue(st, 0, false);
    if (st.op === 'album') return planIssue(st, 0, 'album');
    if (st.op === 'related') return planIssue(st, 0, 'related');
    if (st.op === 'comments' || st.op === 'comments_reply') return commentIssue(st, 0);
    if (st.op === 'danmaku') return danmakuIssue(st, 0);
    if (st.op === 'hot_search') {
        st.metaCacheKey = 'hs|' + hgCloudAuthKey(st);
        var cachedHot = hgMetaCacheGet(st.metaCacheKey);
        if (cachedHot) return ok(cachedHot);
        return hotSearchIssue(st, 0);
    }
    if (st.op === 'person') return personIssue(st, 0);
    if (st.op === 'person_works') return personWorksIssue(st, 0);
    if (st.op === 'account') return accountIssue(st, 0);
    if (st.op === 'related_works') {
        if (st.rwDetail) return rwDetailIssue(st, 0);
        return st.rw && st.rw.fast ? rwFastStart(st) : rwAlbumIssue(st, 0);
    }
    if (st.op === 'favorites') return libFavoritesStart(st);
    if (st.op === 'history') return libHistoryIssue(st, 0);
    if (st.op === 'likes') return libLikesIssue(st, 0);
    if (st.op === 'follows') return libFollowsIssue(st, 0);
    if (st.op === 'reservations') return libReservationsIssue(st, 0);
    if (st.op === 'like') return libLikeStart(st);
    if (st.op === 'favorite') return libFavoriteIssue(st, 0);
    if (st.op === 'follow') return libFollowIssue(st, 0);
    if (st.op === 'reserve') return libReserveIssue(st, 0);
    if (st.op === 'reserve_delete') return libReserveDeleteIssue(st, 0);
    if (st.op === 'progress') return libProgressUpIssue(st, 0);
    if (st.op === 'stats') return libStatsIssue(st, 0);
    if (st.op === 'share') return shareIssue(st, 0);
    if (st.op === 'comment_add' || st.op === 'comment_reply' || st.op === 'danmaku_send') return commentWriteIssue(st, 0);
    if (st.op === 'comment_delete') return commentDeleteIssue(st, 0);
    if (st.op === 'comment_like') return commentLikeIssue(st, 0);
    if (st.op === 'report_comment') return reportCommentIssue(st, 0);
    if (st.op === 'emoticons') return emoticonIssue(st, 0);
    if (st.op === 'upload_picture') return uploadPictureIssue(st);
    return fail('unsupported', 'operation is not supported');
}
function shareTarget(itemId, episodeId) {
    var content = String(episodeId || itemId);
    content = content.replace(/\\/g, '\\\\').replace(/"/g, '\\"');
    var now = Math.floor((new Date()).getTime() / 1000);
    return 'https://novelquickapp.com/hongguo/ug/pages/video-animation-share' +
        '?page_type=video-animation-share&entrance=video_player_share_button' +
        '&share_type=4&share_channel=copy_link&source_channel=copy_link' +
        '&share_timestamp=' + String(now) +
        '&report_params={"content_id":"' + content + '","content_id_type":"video_id"}';
}
function shareIssue(st, hostIdx) {
    var target = shareTarget(st.shareItem, st.shareEpisode);
    st.shareTarget = target;
    return hgLibGetStep(st, 'x_share', HG_PATH_SHARE_SHORT, { target: target }, hostIdx);
}
function onShare(st, res) {
    var r = hgLibReadTop(st, res, shareIssue);
    if (r.err) return r.err;
    var data = r.top.data, link;
    if (typeof data === 'string') link = trim(data);
    else if (isObj(data)) link = txt(data.short_url) || txt(data.url) || txt(data.share_url) || txt(data.link);
    if (!link) return fail('upstream', 'share returned no link');
    return ok({ link: link, target: st.shareTarget });
}
function accountIssue(st, hostIdx) {
    // /reading/user/info answers a guest profile even for an expired cookie.
    // Passport is the endpoint that actually reports an invalid session
    // (data.error_code=13, user_id=0), matching the old Go gateway.
    return signedStep(st, HG_PATH_ACCOUNT_INFO, hgDevicePairs(st.d), HG_READ_HOSTS, hostIdx, 'x_account', HG_PROFILE_LEGACY);
}
function accountProfileIssue(st, hostIdx) {
    var path = st.accV1 ? '/reading/user/info/v' : '/reading/user/info/v1/';
    return signedStep(st, path, hgDevicePairs(st.d), HG_READ_HOSTS, hostIdx, 'x_account_profile', HG_PROFILE_LEGACY);
}
function onAccount(st, res) {
    var retryHost = function () {
        if ((st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) return accountIssue(st, (st.hostIdx || 0) + 1);
        return null;
    };
    if (res.status === 401 || res.status === 403) return ok({ logged_in: false, error: '登录态无效或已过期' });
    if (res.status !== 200 && res.status !== 0) return retryHost() || fail('upstream', 'source request failed');
    var top = parseEnvelope(res.body);
    if (!top) return retryHost() || fail('upstream', 'invalid source response');
    var code = envCode(top);
    if (code !== 0) {
        if (code === '110001') return retryHost() || fail('upstream', 'source request failed');
        if (code === '401' || code === '40100' || code === '403' || code === '40300') {
            return ok({ logged_in: false, error: '登录态无效或已过期' });
        }
        return fail('upstream', 'source request failed');
    }
    var data = isObj(top.data) ? top.data : {};
    var errCode = data.error_code;
    if (errCode !== undefined && errCode !== null && String(errCode) !== '0') {
        if (String(errCode) === '13' || String(errCode) === '401' || String(errCode) === '40100') {
            return ok({ logged_in: false, error: trim(txt(data.description)) || '登录态无效或已过期' });
        }
        return fail('upstream', trim(txt(data.description)) || 'source request failed');
    }
    if (data.is_login === false) return ok({ logged_in: false, error: '登录态无效或已过期' });
    var uid = txt(data.user_id) || txt(data.user_id_str) || txt(data.uid);
    var biz = txt(data.biz_user_id);
    var name = trim(txt(data.screen_name) || txt(data.name) || txt(data.user_name));
    var avatar = httpsUrl(txt(data.avatar_url) || txt(data.avatar_thumb) || txt(data.avatar_larger) || txt(data.avatar));
    if (uid === '0') uid = '';
    if (biz === '0') biz = '';
    if (!uid && !biz && !name && !avatar) return ok({ logged_in: false, error: '登录态无效或已过期' });
    st.acc = { uid: uid || biz, biz: biz, name: name, avatar: avatar };
    st.accV1 = false;
    return accountProfileIssue(st, 0);
}
function onAccountProfile(st, res) {
    var retryHost = function () {
        if ((st.hostIdx || 0) + 1 < HG_READ_HOSTS.length) return accountProfileIssue(st, (st.hostIdx || 0) + 1);
        if (!st.accV1) { st.accV1 = true; return accountProfileIssue(st, 0); }
        return null;
    };
    var info = st.acc || { uid: '', biz: '', name: '', avatar: '' };
    var result = function (profile) {
        var p = profile || {};
        var uid = info.uid || p.uid || p.biz;
        var biz = info.biz || p.biz;
        if (!biz || biz === '0') {
            return fail('unauthorized', '该账号尚未在官方红果 App 初始化资料，请先在手机红果 App 登录一次');
        }
        return ok({
            logged_in: true, user_id: uid || biz, biz_user_id: biz,
            user_name: p.name || info.name, avatar: httpsUrl(p.avatar || info.avatar)
        });
    };
    if (res.status === 401 || res.status === 403) return ok({ logged_in: false, error: '登录态无效或已过期' });
    if (res.status !== 200 && res.status !== 0) return retryHost() || result(null);
    var top = parseEnvelope(res.body);
    if (!top) return retryHost() || result(null);
    if (envCode(top) !== 0) return retryHost() || result(null);
    var data = isObj(top.data) ? top.data : {};
    var errCode = data.error_code;
    if (errCode !== undefined && errCode !== null && String(errCode) !== '0') {
        if (String(errCode) === '13') return ok({ logged_in: false, error: trim(txt(data.description)) || '登录态无效或已过期' });
        return result(null);
    }
    var uid = txt(data.user_id) || txt(data.user_id_str) || txt(data.uid) || txt(data.req_id);
    var biz = txt(data.biz_user_id);
    if (uid === '0') uid = '';
    if (biz === '0') biz = '';
    return result({
        uid: uid, biz: biz,
        name: trim(txt(data.user_name) || txt(data.name) || txt(data.screen_name)),
        avatar: httpsUrl(txt(data.avatar_url) || txt(data.avatar) || txt(data.expand_avatar_url))
    });
}
function hgDetailExtra(video) {
    var ex = {};
    if (!isObj(video)) return ex;
    if (video.content_type !== undefined) ex.content_type = num(video.content_type);
    if (video.series_status !== undefined) ex.series_status = num(video.series_status);
    hgApplyStatus(ex, video, null);
    if (video.followed_cnt !== undefined) ex.follow_count = num(video.followed_cnt);
    if (video.series_play_cnt !== undefined) ex.play_count = num(video.series_play_cnt);
    if (video.digg_cnt !== undefined) {
        ex.digg_count = num(video.digg_cnt);
        ex.like_count = num(video.digg_cnt);
    }
    if (video.comment_count !== undefined) ex.comment_count = num(video.comment_count);
    if (video.favorite_count !== undefined) ex.favorite_count = num(video.favorite_count);
    if (video.has_digg !== undefined) ex.liked = truthy(video.has_digg);
    if (video.followed !== undefined) ex.followed = truthy(video.followed);
    var detailList = isArr(video.video_list) ? video.video_list : [];
    if (detailList.length && isObj(detailList[0])) {
        var firstRow = detailList[0];
        if (!ex.like_count) ex.like_count = num(firstRow.digged_count) || num(firstRow.digg_cnt);
        if (!ex.comment_count) ex.comment_count = num(firstRow.comment_count) || num(firstRow.comment_cnt);
        if (!ex.duration_sec) ex.duration_sec = num(firstRow.duration);
    }
    if (video.hot_score !== undefined) ex.hot_score = num(video.hot_score);
    if (video.is_multi_season !== undefined) ex.multi_season = truthy(video.is_multi_season);
    if (video.season_index !== undefined) ex.season_index = num(video.season_index);
    if (video.related_album_id) ex.album_id = txt(video.related_album_id);
    var detailNovelId = cleanNovelId(video.related_novel_book_id);
    if (detailNovelId) ex.related_novel_book_id = detailNovelId;
    if (isArr(video.series_sub_title_list)) ex.sub_titles = hgFlatTags(video.series_sub_title_list);
    if (isArr(video.video_list) && video.video_list.length) ex.latest_episode = isObj(video.video_list[video.video_list.length - 1]) ? txt(video.video_list[video.video_list.length - 1].vid) : '';
    var infos = isArr(video.secondary_infos) ? video.secondary_infos : [];
    var tags = [], actors = [], roles = [], category = '', creationText = '', i;
    var splitNames = function (raw) {
        var v = trim(txt(raw)), out = [], parts, j;
        v = v.replace(/^(演员|主演|角色)[·:.：\s]+/, '');
        parts = v.split(/[\s、,，/|·]+/);
        for (j = 0; j < parts.length; j++) if (parts[j] && out.indexOf(parts[j]) < 0) out.push(parts[j]);
        return out;
    };
    var addTag = function (text) {
        if (text && tags.indexOf(text) < 0) tags.push(text);
    };
    for (i = 0; i < infos.length; i++) {
        var row = infos[i];
        if (!isObj(row)) continue;
        var type = num(row.data_type), text = trim(txt(row.content));
        if (!text) continue;
        if (type === 0 || type === 43) {
            if (!ex.season_text) ex.season_text = text;
            var sm = /\u7b2c\s*(\d+)\s*\u5b63/.exec(text);
            if (sm && ex.season_index === undefined) ex.season_index = num(sm[1]);
        } else if (type === 3) {
            if (!category) category = text;
            addTag(text);
        } else if (type === 4) {
            if (!ex.score) ex.score = text.replace(/\s*分$/, '');
        } else if (type === 8) {
            if (!ex.author) ex.author = text;
        } else if (type === 9 || type === 40) {
            var listTags = splitNames(text), lt;
            for (lt = 0; lt < listTags.length; lt++) addTag(listTags[lt]);
        } else if (type === 11) {
            if (!isZeroEpisodeStatusText(text)) creationText = text;
        } else if (type === 33) {
            var cast = splitNames(text), c;
            for (c = 0; c < cast.length; c++) if (actors.indexOf(cast[c]) < 0) actors.push(cast[c]);
        } else if (type === 48) {
            var role = splitNames(text), r;
            for (r = 0; r < role.length; r++) if (roles.indexOf(role[r]) < 0) roles.push(role[r]);
        }
    }
    if (creationText && (!isObj(video) || !video.episode_right_text || isZeroEpisodeStatusText(video.episode_right_text))) {
        ex.status_text = creationText;
    }
    if (category) ex.category = category;
    if (tags.length) ex.tags = tags;
    if (actors.length) ex.actors = actors;
    if (roles.length) ex.roles = roles;
    return ex;
}
function hgMergeDetailExtra(item, video, data) {
    var ex = item.extra || (item.extra = {});
    if (isObj(video)) {
        var more = hgDetailExtra(video), k;
        for (k in more) if (Object.prototype.hasOwnProperty.call(more, k)) {
            if (more[k] !== '' && more[k] !== null && more[k] !== undefined) ex[k] = more[k];
        }
        if (!item.title && txt(video.series_title)) item.title = txt(video.series_title);
        if (!item.description && txt(video.series_intro)) item.description = txt(video.series_intro);
        if (!item.episode_count && num(video.episode_cnt)) item.episode_count = num(video.episode_cnt);
        if (!item.cover && txt(video.series_cover)) item.cover = jpegCover(txt(video.series_cover));
        if (isArr(more.tags) && more.tags.length) item.tags = more.tags;
        if (txt(ex.status_text)) item.badges = [txt(ex.status_text)];
    }
    var rb = data && (data.video_relate_book || (video && video.video_relate_book));
    var b = isObj(rb) ? (isObj(rb.book_info) ? rb.book_info : rb) : null;
    var fallbackNovelId = cleanNovelId(ex.related_novel_book_id);
    var nid = b ? (cleanNovelId(b.book_id) || cleanNovelId(b.book_id_str) || fallbackNovelId) : fallbackNovelId;
    if (nid) {
        if (b) {
            ex.related_novel = {
                book_id: nid, title: trim(txt(b.book_name) || txt(b.title)),
                short_title: trim(txt(b.book_short_name) || txt(b.short_title)),
                status: novelStatusNum(b.creation_status !== undefined ? b.creation_status : b.status),
                tags: hgFlatTags(b.tags), reads: num(b.read_count),
                cover_url: jpegCover(httpsUrl(txt(b.thumb_url) || txt(b.cover_url) || txt(b.cover)))
            };
        } else {
            ex.related_novel = { book_id: nid, status: -1 };
        }
        ex.related_novel_book_id = nid;
    } else {
        delete ex.related_novel_book_id;
        delete ex.related_novel;
    }
    return item;
}
function onDetailExtra(st, res) {
    var item = st.baseDetail;
    st.baseDetail = null;
    if (!item) return fail('upstream', 'detail state lost');
    if (res.status === 200 || res.status === 0) {
        var top = parseEnvelope(res.body);
        if (top && envCode(top) === 0) {
            var data = isObj(top.data) ? top.data : {};
            var video = isObj(data.video_data) ? data.video_data : null;
            if (video) {
                hgMergeDetailExtra(item, video, data);
                if (isAlbumVideo(video)) {
                    st.baseDetail = item;
                    st.albumMode = 'detail';
                    return albumDetailIssue(st, 0);
                }
            }
        }
    }
    return ok(item);
}
function onEpisodesDetailPost(st, res) {
    if (res.status === 200 || res.status === 0) {
        var top = parseEnvelope(res.body);
        if (top && envCode(top) === 0) {
            var data = isObj(top.data) ? top.data : {};
            var video = isObj(data.video_data) ? data.video_data : null;
            if (video) {
                if (isAlbumVideo(video)) {
                    st.albumMode = 'episodes';
                    return albumDetailIssue(st, 0);
                }
                var rows = episodeRows(video);
                if (rows.length) return episodePage(st, video);
            }
        }
    }
    return ok({ item_id: st.itemId, items: [], has_more: false });
}
function hgResumeExt(st, res) {
    if (st.stage === 'x_detail_direct') return onDetail(st, res);
    if (st.stage === 'x_detail_post') return onDetailExtra(st, res);
    if (st.stage === 'x_feed' || st.stage === 'x_feed_more' || st.stage === 'x_feed_preload') return onFeed(st, res);
    if (st.stage === 'x_suggest') return onSuggest(st, res);
    if (st.stage === 'x_rank' || st.stage === 'x_rank_meta') return onRank(st, res);
    if (st.stage === 'x_new' || st.stage === 'x_calendar') return onNewRelease(st, res);
    if (st.stage === 'x_category' || st.stage === 'x_category_meta') return onCategory(st, res);
    if (st.stage === 'x_album' || st.stage === 'x_related') return onPlan(st, res);
    if (st.stage === 'x_album_detail') return onAlbumDetail(st, res);
    if (st.stage === 'x_episodes_detail_post') return onEpisodesDetailPost(st, res);
    if (st.stage === 'x_comments' || st.stage === 'x_comments_reply' || st.stage === 'x_danmaku') return onCommentOrDanmaku(st, res);
    if (st.stage === 'x_hot_search') return onHotSearch(st, res);
    if (st.stage === 'x_person') return onPerson(st, res);
    if (st.stage === 'x_person_tabs') return onPersonTabs(st, res);
    if (st.stage === 'x_person_works') return onPersonWorks(st, res);
    if (st.stage === 'x_share') return onShare(st, res);
    if (st.stage === 'x_comment_write') return onCommentWrite(st, res);
    if (st.stage === 'x_comment_delete') return onCommentDelete(st, res);
    if (st.stage === 'x_comment_like') return onCommentLike(st, res);
    if (st.stage === 'x_report_comment') return onReportComment(st, res);
    if (st.stage === 'x_emoticons') return onEmoticons(st, res);
    if (st.stage === 'x_upload_picture') return onUploadPicture(st, res);
    if (st.stage === 'x_account') return onAccount(st, res);
    if (st.stage === 'x_account_profile') return onAccountProfile(st, res);
    if (st.stage === 'x_rw_parallel') return onRwParallel(st, res);
    if (st.stage === 'x_rw_detail') return onRwDetail(st, res);
    if (st.stage === 'x_rw_album') return onRwAlbum(st, res);
    if (st.stage === 'x_rw_album_detail') return onRwAlbumDetail(st, res);
    if (st.stage === 'x_rw_rec') return onRwRec(st, res);
    if (st.stage === 'x_rw_search') return onRwSearch(st, res, false);
    if (st.stage === 'x_rw_comic_search') return onRwSearch(st, res, true);
    if (st.stage === 'x_rw_rel_search') return onRwRelSearch(st, res);
    if (st.stage === 'x_rw_hydrate') return onRwHydrate(st, res);
    if (st.stage === 'x_rw_discover') return onRwDiscover(st, res);
    if (st.stage === 'x_lib_user') return onLibUser(st, res);
    if (st.stage === 'x_lib_fav_list') return onLibFavList(st, res);
    if (st.stage === 'x_lib_fav_pack') return onLibFavPack(st, res);
    if (st.stage === 'x_lib_history') return onLibHistory(st, res);
    if (st.stage === 'x_lib_likes') return onLibLikes(st, res);
    if (st.stage === 'x_lib_follows') return onLibFollows(st, res);
    if (st.stage === 'x_lib_res') return onLibReservations(st, res);
    if (st.stage === 'x_lib_like_detail') return onLibLikeDetail(st, res);
    if (st.stage === 'x_lib_like') return onLibLike(st, res);
    if (st.stage === 'x_lib_fav_set') return onLibWrite(st, res, function (s, h) { return libFavoriteIssue(s, h); });
    if (st.stage === 'x_lib_follow_set') return onLibWrite(st, res, function (s, h) { return libFollowIssue(s, h); });
    if (st.stage === 'x_lib_res_set') return onLibWrite(st, res, function (s, h) { return libReserveIssue(s, h); });
    if (st.stage === 'x_lib_res_del') return onLibWrite(st, res, function (s, h) { return libReserveDeleteIssue(s, h); });
    if (st.stage === 'x_lib_prog_up') return onLibProgressUp(st, res);
    if (st.stage === 'x_lib_prog_hist') return onLibWrite(st, res, function (s, h) { return libProgressHistIssue(s, h); });
    if (st.stage === 'x_lib_stats') return onLibStats(st, res);
    return fail('upstream', 'unexpected source state');
}

/* ---------------------------------------------------------------- comments / danmaku (comment API has its own Argus/Ladon/Gorgon) */
var HG_COMMENT_UA = 'com.phoenix.read/73532 (Linux; U; Android 16; zh_CN; 25053RT47C; Build/BP2A.250605.031.A3; Cronet/TTNetVersion:04657795 2026-01-23 QuicVersion:c67e9834 2025-09-08)';
var FQ_ARGUS_SECRET = unhex('ac1adaae95a7af94a5114ab3b3a97dd80050aa0a39314c40528caec95256c28c');
var FQ_ARGUS_MASK = unhex('d04ffdffd04ffdff');
var FQ_ARGUS_HEAD = unhex('a6e783ee7001100918');
var FQ_ARGUS_TAIL = unhex('567b');
var FQ_ARGUS_PREFIX = unhex('3ccc');
var FQ_ARGUS_SALT = unhex('3ccc567b');
var FQ_GORGON_CONST = [0x00, 0x01, 0x07, 0x04];

function fqSimonKeys(seed32) {
    var k = [], i, x, pos, z = [0x3dc94c3a, 0x046d678b];
    for (i = 0; i < 4; i++) k[i] = u64leBytes(seed32, i * 8);
    for (i = 4; i < 72; i++) {
        x = p_xor(rol64(k[i - 1], 61), k[i - 3]);
        x = p_xor(x, rol64(x, 63));
        pos = (i - 4) % 62;
        k[i] = p_xor(p_not(k[i - 4]), x);
        k[i] = p_xor(k[i], [0, (v5Bit64(z, pos) ^ 3) >>> 0]);
    }
    return k;
}
function fqSimonEncrypt(data, keys) {
    var out = data.slice(), at, a, b, i, t, next;
    for (at = 0; at + 16 <= out.length; at += 16) {
        a = u64leBytes(out, at); b = u64leBytes(out, at + 8);
        for (i = 0; i < 72; i++) {
            t = p_xor(p_and(rol64(b, 1), rol64(b, 8)), rol64(b, 2));
            t = p_xor(t, keys[i]);
            next = p_xor(a, t); a = b; b = next;
        }
        u64writeLE(out, at, a); u64writeLE(out, at + 8, b);
    }
    return out;
}
function fqSignGorgon(query, ts, nonce) {
    var first = ((nonce[0] % 7 + 1) << 5) & 255;
    var second = (0xe0 | (nonce[1] & 0x0f)) & 255;
    var input = [], i, q = md5(utf8(query)), key = [0x4a, 0, 0x16, second, 0x47, 0x6c, 0, first];
    for (i = 0; i < 20; i++) input[i] = 0;
    for (i = 0; i < 4; i++) input[i] = q[i];
    for (i = 0; i < 4; i++) input[12 + i] = FQ_GORGON_CONST[i];
    var tsb = be32(ts);
    for (i = 0; i < 4; i++) input[16 + i] = tsb[i];
    var o = rc4Gorgon(input, key);
    for (i = 0; i < 20; i++) {
        var v = o[i], swapped = ((v << 4) | (v >> 4)) & 255, next = o[(i + 1) % 20];
        o[i] = (bitrev8((swapped ^ next) & 255) ^ 0xeb) & 255;
    }
    return hex([0x84, 0x04, first, second, 0, 0].concat(o));
}
function fqSignLadon(ts, salt) {
    var buf = salt.concat(utf8('8662')), ascii = utf8(hex(md5(buf)));
    var queue = [u64leBytes(ascii, 16), u64leBytes(ascii, 24)], qBuf = queue.slice(), qHead = 0;
    var left = u64leBytes(ascii, 0), right = u64leBytes(ascii, 8), keys = [], i, next;
    for (i = 0; i < 34; i++) {
        keys[i] = left;
        next = p_xor(p_add(rol64(right, 56), left), [0, i >>> 0]);
        qBuf.push(next);
        left = p_xor(next, rol64(left, 3));
        right = qBuf[qHead]; qHead++;
    }
    var plain = v5Pkcs7(utf8(String(ts) + '-1611921764-3019'));
    var out = salt.slice(), at, a, b, j, rk;
    for (at = 0; at < plain.length; at += 16) {
        a = u64leBytes(plain, at); b = u64leBytes(plain, at + 8);
        for (j = 0; j < 34; j++) {
            rk = keys[j];
            b = p_xor(rk, p_add(a, rol64(b, 56)));
            a = p_xor(b, rol64(a, 3));
        }
        u64writeLE(plain, at, a); u64writeLE(plain, at + 8, b);
    }
    return b64(out.concat(plain));
}
function fqSignArgus(query, ts, nonce) {
    var randomVal = (nonce[6] | (nonce[7] << 8) | (nonce[8] << 16) | (nonce[9] << 24)) >>> 0;
    var nested = v5Int(1, 2 + (nonce[10] % 49) * 2).concat(v5Int(2, 1388734), v5Int(3, 1388734), v5Int(4, 1388734));
    var zero16 = zeros16(), sm3Zero = sm3(zero16), sm3Query = sm3(utf8(query));
    var msg = v5Int(1, 0x40401252).concat(
        v5Int(2, 2), v5Int(3, randomVal),
        v5Bytes(4, utf8('3019')), v5Bytes(6, utf8('1611921764')),
        v5Bytes(7, utf8('6.8.1.32')), v5Bytes(8, utf8('v04.07.01-ml-android')),
        v5Int(9, 135135744), v5Bytes(10, [0, 0, 0, 0, 0, 0, 0, 0]),
        v5Int(12, ts * 2), v5Bytes(13, sm3Zero.slice(0, 6)), v5Bytes(14, sm3Query.slice(0, 6)),
        v5Bytes(15, nested), v5Bytes(20, utf8('none')), v5Int(21, 738)
    );
    var derived = sm3(FQ_ARGUS_SECRET.concat(FQ_ARGUS_SALT, FQ_ARGUS_SECRET));
    var keys = fqSimonKeys(derived), enc = fqSimonEncrypt(v5Pkcs7(msg), keys);
    var joined = FQ_ARGUS_MASK.concat(enc), i;
    for (i = 0; i < enc.length; i++) joined[FQ_ARGUS_MASK.length + i] = (enc[i] ^ FQ_ARGUS_MASK[i % 8]) & 255;
    joined.reverse();
    var container = FQ_ARGUS_HEAD.concat(joined, FQ_ARGUS_TAIL);
    var key = md5(FQ_ARGUS_SECRET.slice(0, 16)), iv = md5(FQ_ARGUS_SECRET.slice(16, 32));
    var cipher = aesCbcRaw(v5Pkcs7(container), key, iv);
    return b64(FQ_ARGUS_PREFIX.concat(cipher));
}
function hgCommentQuery(nowMs, d) {
    return qencode({
        _rticket: String(nowMs), ac: 'wifi', aid: '8662', app_name: 'novelread',
        channel: 'update_64', device_brand: 'Redmi', device_id: d.DeviceID,
        device_platform: 'android', device_type: '25053RT47C', dpi: '520', iid: d.InstallID,
        language: 'zh', manifest_version_code: '73532', os: 'android', os_api: '36',
        os_version: '16', resolution: '1280*2772', ssmix: 'a', update_version_code: '73532',
        version_code: '73532', version_name: '7.3.5.32'
    });
}
function commentStep(st, stage, relPath, payload, source, channel, hostIdx, extraHeaders) {
    var now = (new Date()).getTime(), d = st.d;
    var query = hgCommentQuery(now, d);
    var ts = Math.floor(now / 1000);
    var nonce = [], i;
    for (i = 0; i < 11; i++) nonce.push(rndByte());
    var bodyText = JSON.stringify(payload);
    var headers = {
        'User-Agent': HG_COMMENT_UA,
        'Accept': 'application/json',
        'Content-Type': 'application/json; charset=utf-8',
        'x-xs-from-web': '0',
        'sdk-version': '2',
        'comment-source': String(source),
        'server-channel': String(channel),
        'X-Gorgon': fqSignGorgon(query, ts, nonce),
        'X-Khronos': String(ts),
        'X-SS-Req-Ticket': String(now),
        'X-Argus': fqSignArgus(query, ts, nonce),
        'X-Ladon': fqSignLadon(ts, nonce.slice(2, 6))
    };
    var authCookie = hgAuthCookie(st), authToken = hgAuthToken(st);
    headers['Cookie'] = hgCookie(d, authCookie);
    if (authToken) headers['x-tt-token'] = authToken;
    if (extraHeaders) for (i in extraHeaders) if (Object.prototype.hasOwnProperty.call(extraHeaders, i)) headers[i] = extraHeaders[i];
    var url = 'https://' + HG_COMMENT_HOST + '/novel/commentapi/' + relPath + '/v1/?' + query;
    st.stage = stage; st.hostIdx = hostIdx;
    return { type: 'http', request: { method: 'POST', url: url, headers: headers, body: bodyText }, state: st };
}
function commentTypeOf(raw, hasEpisode) {
    var k = trim(txt(raw)).toLowerCase();
    if (k === 'danmaku' || k === '弹幕') return 20;
    if (k === 'short' || k === 'short_review' || k === '短评') return 2;
    if (k === 'review' || k === '剧评') return 2;
    if (k === 'comment' || k === '评论' || k === '') return hasEpisode ? 4 : 2;
    return 4;
}
function commentWriteIssue(st, hostIdx) {
    var type = st.commentType, isSeries = type === 2 || !st.episodeId;
    var group = type === 20 ? st.episodeId : (isSeries ? st.itemId : st.episodeId);
    var groupType = isSeries ? 1 : 30;
    var offsetMs = type === 20 ? Math.floor(st.commentOffset * 1000) : 0;
    var shark = { enter_from: 'MainFragmentActivity', page_list: 'MainFragmentActivity', previous_page: '' };
    if (type === 20) { shark.aid = '8662'; shark.type = 'short_play'; }
    var business = {
        add_one_parent_id: type === 20 && st.commentReply ? st.commentReply : '',
        book_id: st.itemId, has_aigc_content: false, ignore_urge_rule: false,
        log_extra: {}, offset: offsetMs, preset_text_id: '', shark_param: shark, text_feature: {}
    };
    if (type === 20) {
        business.offset_time = offsetMs;
        business.color = '#FFFFFF';
        business.danmaku_type = 1;
    }
    var commit = type === 20 ? 1500 : (st.commentReply ? 9 : 3);
    var body = {
        aid: 8662, business_param: business, commit_source: commit,
        data_type: type, group_id: group, group_type: groupType, text: st.commentText
    };
    if (type === 20) {
        body.comment_source = 601; body.server_channel = 1000;
        body.comment_type = 20; body.rich_text = [];
    }
    if (st.commentReply && type !== 20) body.reply_to_comment_id = st.commentReply;
    var rel = st.commentReply && type !== 20 ? 'reply/add' : 'comment/add';
    return commentStep(st, 'x_comment_write', rel, body,
        type === 20 ? 601 : 4, type === 20 ? 1000 : 18, hostIdx);
}
function commentDeleteIssue(st, hostIdx) {
    var k = st.commentKind, dataType = 4, serviceID = 4;
    if (k === 'danmaku' || k === '弹幕') { dataType = 4; serviceID = 20; }
    else if (k === 'reply' || k === 'review_reply') { dataType = 9; serviceID = 4; }
    else if (commentTypeOf(k, true) === 2) { serviceID = 2; }
    var body = { comment_id: st.commentId, data_type: dataType, service_id: serviceID };
    if (serviceID === 20) body.aid = 8662;
    return commentStep(st, 'x_comment_delete', 'comment/del', body, 4, 18, hostIdx);
}
function commentLikeIssue(st, hostIdx) {
    var type = st.commentType;
    var group = (type === 20 || type === 4) && st.episodeId ? st.episodeId : (st.itemId || st.episodeId);
    var shark = { enter_from: 'MainFragmentActivity', page_list: 'MainFragmentActivity', previous_page: '' };
    if (type === 20) {
        shark.action_source = 'outer_show_digg_source';
        shark.section_id = st.itemId;
        shark.target = st.commentId;
    }
    var body = {
        action_type: st.liked ? 8 : 9, business_param: { shark_param: shark },
        comment_type: type, group_id: group, object_id: st.commentId, object_type: 2
    };
    return commentStep(st, 'x_comment_like', 'comment/do_action', body, 4, 18, hostIdx);
}
function reportCommentIssue(st, hostIdx) {
    var body = {
        aid: 8662, business_param: {}, comment_id: st.commentId,
        comment_type: st.commentType, reason: st.reason,
        reason_id: st.reasonId, reason_type: st.reasonType
    };
    return commentStep(st, 'x_report_comment', 'comment/report', body, 4, 18, hostIdx);
}
function commentWriteError(res) {
    if (res.status === 401 || res.status === 403) return fail('unauthorized', '请先登录');
    if (res.status === 401 || res.status === 403) return fail('unauthorized', '请先登录');
    if (res.status !== 200 && res.status !== 0) return fail('upstream', 'comments request failed');
    var top = parseEnvelope(res.body);
    if (!top) return fail('upstream', 'invalid comments response');
    var code = envCode(top);
    if (code !== 0) {
        var mapped = mapCode(code);
        var msg = trim(txt(top.message)) || trim(txt(top.debug_info)) || trim(txt(top.msg));
        if (mapped && mapped.type === 'error' && mapped.code && mapped.code !== 'upstream') {
            if (mapped.code === 'bad_request' && msg) return fail('bad_request', msg);
            return mapped;
        }
        if (msg) return fail('bad_request', msg);
        return mapped || fail('upstream', 'source request failed');
    }
    return { top: top, data: isObj(top.data) ? top.data : {} };
}
function onCommentWrite(st, res) {
    var r = commentWriteError(res);
    if (r.type === 'error') return r;
    var data = r.data;
    var info = isObj(data.comment_info) ? data.comment_info : (isObj(data.comment) ? data.comment : (isObj(data.reply) ? data.reply : null));
    var id = info ? (txt(info.comment_id) || txt(info.reply_id)) : (txt(data.comment_id) || txt(data.reply_id));
    return ok({ id: id, text: st.commentText, kind: st.commentKind, offset: st.commentOffset });
}
function onCommentDelete(st, res) {
    var r = commentWriteError(res);
    if (r.type === 'error') return r;
    return ok({ ok: true, comment_id: st.commentId });
}
function onCommentLike(st, res) {
    var r = commentWriteError(res);
    if (r.type === 'error') return r;
    return ok({ comment_id: st.commentId, liked: st.liked });
}
function onReportComment(st, res) {
    var r = commentWriteError(res);
    if (r.type === 'error') return r;
    return ok({ ok: true, comment_id: st.commentId });
}
function readingGetStep(st, stage, path, extra, hostIdx) {
    var p = hgBaseParams(st.d), k;
    if (extra) for (k in extra) if (Object.prototype.hasOwnProperty.call(extra, k)) p[k] = extra[k];
    var headers = {
        'x-ss-dp': '8662', 'lc': '101',
        'x-reading-request': String((new Date()).getTime()) + '-' + String(rnd32())
    };
    return signedStep(st, path, p, HG_READ_HOSTS, hostIdx, stage, HG_PROFILE_LEGACY, headers);
}
function emoticonIssue(st, hostIdx) {
    var p = {
        search_type: String(st.emoSearch), source_type: '1',
        count: String(st.emoCount), offset: String(st.emoOffset)
    };
    if (st.emoSearch === 4) p.keyword = 'profile';
    else if (st.emoKeyword) p.keyword = st.emoKeyword;
    return readingGetStep(st, 'x_emoticons', HG_PATH_EMOTICON, p, hostIdx);
}
function onEmoticons(st, res) {
    var r = hgLibReadTop(st, res, emoticonIssue);
    if (r.err) return r.err;
    var data = r.top.data;
    var rows = isArr(data) ? data : [];
    if (!isArr(data)) {
        if (isObj(data)) {
            if (isArr(data.info_list)) rows = data.info_list;
            else if (isArr(data.emoticon_list)) rows = data.emoticon_list;
            else if (isArr(data.data_list)) rows = data.data_list;
            else if (isArr(data.items)) rows = data.items;
        }
    }
    var items = [], i, row;
    for (i = 0; i < rows.length && items.length < Math.min(st.emoCount, 100); i++) {
        row = rows[i];
        if (!isObj(row)) continue;
        var image = isObj(row.image) ? row.image : row;
        var id = txt(row.id) || txt(row.emoticon_id) || txt(image.image_id) || txt(image.id);
        var name = txt(row.name) || txt(row.emoticon_name) || txt(image.desc) || txt(image.name);
        var url = txt(row.url) || txt(row.emoticon_url) || txt(image.dynamic_url) || txt(image.web_url) || txt(image.expand_web_url) || txt(image.url);
        if (!url && !name && !id) continue;
        if (!id) id = name || ('e' + String(i));
        items.push({ id: id, name: name || id, url: url });
    }
    return ok({ items: items, has_more: false, next: '', next_cursor: '' });
}
function uploadPictureIssue(st) {
    var d = st.d, data = b64dec(st.uploadData), name = st.uploadName;
    if (!data || !data.length) return fail('bad_request', '图片为空或过大');
    var lower = name.toLowerCase(), mime = 'application/octet-stream';
    if (/\.png$/.test(lower)) mime = 'image/png';
    else if (/\.jpe?g$/.test(lower)) mime = 'image/jpeg';
    else if (/\.gif$/.test(lower)) mime = 'image/gif';
    else if (/\.webp$/.test(lower)) mime = 'image/webp';
    var boundary = '----FPV2' + hex([rndByte(), rndByte(), rndByte(), rndByte(), rndByte(), rndByte(), rndByte(), rndByte()]);
    var head = utf8('--' + boundary + '\r\nContent-Disposition: form-data; name="picture"; filename="' + name + '"\r\nContent-Type: ' + mime + '\r\n\r\n');
    var tail = utf8('\r\n--' + boundary + '--\r\n');
    var bodyBytes = head.concat(data, tail);
    var query = qencode(hgBaseParams(d));
    var headers = {
        'User-Agent': hgUserAgent(d, HG_VCODE),
        'Accept': 'application/json',
        'Content-Type': 'multipart/form-data; boundary=' + boundary,
        'x-ss-dp': '8662', 'lc': '101',
        'x-reading-request': String((new Date()).getTime()) + '-' + String(rnd32()),
        'Cookie': hgCookie(d, hgAuthCookie(st))
    };
    var authToken = hgAuthToken(st);
    if (authToken) headers['x-tt-token'] = authToken;
    var encodedBody = b64(bodyBytes);
    delete st.uploadData;
    st.stage = 'x_upload_picture'; st.hostIdx = 0;
    return {
        type: 'http',
        request: {
            method: 'POST',
            url: 'https://' + HG_READ_HOSTS[0] + HG_PATH_UPLOAD_PICTURE + '?need_encrypt=0&' + query,
            headers: headers, body_base64: encodedBody
        },
        state: st
    };
}
function onUploadPicture(st, res) {
    if (res.status === 401 || res.status === 403) return fail('unauthorized', '请先登录');
    if (res.status !== 200 && res.status !== 0) return fail('upstream', 'picture upload failed');
    var top = parseEnvelope(res.body);
    if (!top) return fail('upstream', 'invalid upload response');
    var code = envCode(top);
    if (code !== 0) return mapCode(code);
    var data = top.data, url = '', uri = '';
    if (typeof data === 'string') url = trim(data);
    else if (isObj(data)) {
        url = txt(data.url) || txt(data.image_url) || txt(data.web_url) || txt(data.dynamic_url);
        uri = txt(data.web_uri) || txt(data.uri);
        if (!url && uri) url = 'https://p3-novel.byteimg.com/' + uri;
    }
    if (!url && typeof top.data === 'string' && top.web_uri) uri = txt(top.web_uri);
    if (uri && !url) url = 'https://p3-novel.byteimg.com/' + uri;
    return ok({ url: url, web_uri: uri });
}
function commentIssue(st, hostIdx) {
    var a = st.args, itemId = st.itemId, epId = st.episodeId;
    var kind = trim(txt(a.kind)).toLowerCase();
    var cursor = trim(txt(a.cursor));
    var limit = num(a.limit);
    if (limit < 1 || limit > 100) limit = 20;
    var payload, relPath, source, channel, seriesKind;
    if (st.op === 'comments_reply') {
        seriesKind = commentTypeOf(kind, !!epId) === 2 || !epId;
        st.commentSeries = seriesKind;
        var cid = st.commentId;
        if (seriesKind) {
            payload = {
                comment_id: cid, comment_source: 501, comment_type: 2, group_id: itemId, group_type: 1,
                server_channel: 34, count: Math.min(limit, 20), cursor: cursor,
                business_param: { book_id: itemId, need_count: cursor === '', real_level: 2 }
            };
            source = 501; channel = 34;
        } else {
            payload = {
                aid: 8662, comment_id: cid, comment_source: 504, comment_type: 4, compliance_status: 0,
                count: Math.min(limit, 20), cursor: cursor, group_id: epId, group_type: 30, server_channel: 18,
                business_param: { book_id: itemId, need_count: false }
            };
            source = 504; channel = 18;
        }
        relPath = 'reply/list/' + encodeURIComponent(cid);
        return commentStep(st, 'x_comments_reply', relPath, payload, source, channel, hostIdx);
    }
    st.commentSeries = commentTypeOf(kind, !!epId) === 2 || !epId;
    if (st.commentSeries) {
        payload = {
            comment_source: 1, server_channel: 34, group_id: itemId, group_type: 1, comment_type: 2,
            sort: 1, count: Math.min(limit, 10), business_param: { book_id: itemId, need_count: true, real_level: 2, req_type: 0 }
        };
        if (cursor) payload.cursor = cursor;
        relPath = 'comment/list/' + encodeURIComponent(itemId); source = 1; channel = 34;
    } else {
        payload = {
            aid: 8662, comment_source: 4, server_channel: 18, group_id: epId, group_type: 30, comment_type: 4,
            sort: 1, need_count: true, count: Math.min(limit, 30), cursor: cursor, compliance_status: 0,
            business_param: { book_id: itemId, req_type: 0 }
        };
        relPath = 'comment/list/' + encodeURIComponent(epId); source = 4; channel = 18;
    }
    return commentStep(st, 'x_comments', relPath, payload, source, channel, hostIdx);
}
function commentImageUrl(raw) {
    var s = trim(txt(raw));
    if (s.indexOf('//') === 0) s = 'https:' + s;
    else if (/^http:\/\//i.test(s)) s = 'https://' + s.slice(7);
    else if (s && !/^https:\/\//i.test(s) && /^[\w.-]+\//.test(s)) s = 'https://p3-novel.byteimg.com/' + s;
    if (!/^https:\/\/[^\s\/?#\x00-\x1f\x7f]+(?:[/?#][^\s\x00-\x1f\x7f]*)?$/i.test(s)) return '';
    return s;
}
function commentImagesFrom(content) {
    if (!isObj(content) || !isObj(content.image_data_list)) return [];
    var rows = isArr(content.image_data_list.image_data) ? content.image_data_list.image_data : [];
    var out = [], i, rm, full, thumb, w, h, img;
    for (i = 0; i < rows.length && out.length < 16; i++) {
        rm = rows[i];
        if (!isObj(rm)) continue;
        full = commentImageUrl(rm.web_url) || commentImageUrl(rm.expand_web_url) || commentImageUrl(rm.web_uri);
        if (!full) continue;
        thumb = commentImageUrl(rm.web_uri) || full;
        w = num(rm.width); h = num(rm.height);
        img = { url: full, thumb_url: thumb };
        if (w > 0) img.width = w;
        if (h > 0) img.height = h;
        out.push(img);
    }
    return out;
}
function commentItemFrom(cm, row, isReply, seriesDim) {
    if (!isObj(cm)) return null;
    var common = isObj(cm.common) ? cm.common : {};
    var st = isObj(cm.stat) ? cm.stat : (isObj(row) && isObj(row.stat) ? row.stat : {});
    var id = txt(cm.comment_id) || txt(cm.reply_id);
    var contentObj = common.content && isObj(common.content) ? common.content : {};
    var text = trim(txt(contentObj.text));
    var images = commentImagesFrom(contentObj);
    if (!id || (!text && !images.length)) return null;
    var base = common.user_info && common.user_info.base_info && isObj(common.user_info.base_info) ? common.user_info.base_info : {};
    var author = trim(txt(base.user_name)) || '红果用户';
    var avatar = httpsUrl(txt(base.user_avatar) || txt(base.expand_user_avatar));
    var created = num(common.create_timestamp);
    var likes = num(st.digg_count), replies = num(st.reply_count);
    var expand = isObj(cm.expand) ? cm.expand : {};
    var score = seriesDim ? trim(txt(expand.score)) : '';
    var replyTo = '';
    if (isReply && isObj(row)) {
        var toReplyId = trim(txt(row.reply_to_reply_id));
        if (toReplyId && toReplyId !== '0') {
            var toUser = row.reply_to_user_info && isObj(row.reply_to_user_info) ? row.reply_to_user_info : {};
            var toBase = toUser.base_info && isObj(toUser.base_info) ? toUser.base_info : {};
            replyTo = trim(txt(toBase.user_name));
        }
    }
    var action = isObj(cm.user_action) ? cm.user_action : (isObj(row) && isObj(row.user_action) ? row.user_action : {});
    var liked = truthy(action.user_digg) || truthy(action.digg) || truthy(action.liked);
    var userInfo = common.user_info && isObj(common.user_info) ? common.user_info : {};
    var userTags = userInfo.user_tag && isObj(userInfo.user_tag) ? userInfo.user_tag : {};
    var titleInfo = isArr(userTags.user_title_info) ? userTags.user_title_info : [];
    var mine = false, ti;
    for (ti = 0; ti < titleInfo.length; ti++) {
        if (isObj(titleInfo[ti]) && txt(titleInfo[ti].en_title) === 'me_8662') { mine = true; break; }
    }
    var out = {
        id: id, text: text, user_name: author, avatar: avatar,
        created_at: created, like_count: likes, reply_count: replies,
        liked: liked, is_mine: mine
    };
    if (images.length) out.images = images;
    if (score) out.score = score;
    if (replyTo) out.reply_to = replyTo;
    if (isReply) out.is_reply = true;
    return out;
}
function commentPageParse(data, isReply, cursor, seriesDim) {
    var rows = isArr(isReply ? data.reply_list : data.data_list) ? (isReply ? data.reply_list : data.data_list) : [];
    var items = [], seen = {}, i, row, cm, item;
    for (i = 0; i < rows.length && items.length < 100; i++) {
        row = rows[i];
        if (!isObj(row)) continue;
        if (isReply) {
            var common = isObj(row.Common) ? row.Common : (isObj(row.common) ? row.common : null);
            if (!common) continue;
            cm = { comment_id: txt(row.reply_id), common: common, stat: row.stat };
        } else {
            cm = row.comment;
            if (isObj(cm) && isObj(cm.common)) {
                var stStatus = cm.common.status;
                if (stStatus !== undefined && stStatus !== null && stStatus !== '' && num(stStatus) !== 1) continue;
            }
        }
        item = commentItemFrom(cm, row, isReply, seriesDim);
        if (!item || seen[item.id]) continue;
        seen[item.id] = 1;
        items.push(item);
    }
    var info = isObj(data.common_list_info) ? data.common_list_info : (isObj(data.comment_list_info) ? data.comment_list_info : {});
    var hasMore = truthy(info.has_more), next = txt(info.cursor);
    if (hasMore && (!next || next === cursor)) { hasMore = false; next = ''; }
    if (hasMore && /^\d+$/.test(next) && /^\d+$/.test(cursor) && num(next) <= num(cursor)) { hasMore = false; next = ''; }
    if (hasMore && next && cursor) {
        try {
            var nj = JSON.parse(next), cj = JSON.parse(cursor);
            if (isObj(nj) && isObj(cj) && nj.offset !== undefined && cj.offset !== undefined &&
                num(nj.offset) <= num(cj.offset)) { hasMore = false; next = ''; }
        } catch (_) {}
    }
    if (!hasMore) next = '';
    var out = { items: items, total: num(info.total), next: next, has_more: hasMore, source: 'hongguo' };
    if (seriesDim) {
        var extra = isObj(data.extra) ? data.extra : {};
        var bookInfo = isObj(extra.book_info) ? extra.book_info : {};
        var avg = trim(txt(bookInfo.score)) || trim(txt(extra.credibility_score));
        var avgCount = num(extra.score_cnt) || num(extra.credibility_score_count);
        if (avg) out.score = avg;
        if (avgCount > 0) out.score_count = avgCount;
    }
    return out;
}
var HG_DANMAKU_MAX_PAGES = 20;
function danmakuIssue(st, hostIdx) {
    var cur = st.dmCur;
    var payload = {
        aid: 8662, comment_source: 601, server_channel: 1000, comment_type: 20, compliance_status: 0,
        count: 90, cursor: cur.n || '', group_id: st.episodeId, group_type: 30, sort: 1,
        business_param: {
            book_id: st.itemId, start_offset_time: cur.t, playlet_item_duration: cur.d,
            need_danmaku_guide_type: [1, 3, 4, 2]
        }
    };
    return commentStep(st, 'x_danmaku', 'comment/list/' + encodeURIComponent(st.episodeId), payload, 601, 1000, hostIdx);
}
function danmakuParsePage(data) {
    var rows = isArr(data.data_list) ? data.data_list : [], items = [], i, row, c, off, text, seen = {};
    for (i = 0; i < rows.length; i++) {
        row = rows[i];
        if (!isObj(row) || !isObj(row.comment)) continue;
        c = row.comment;
        off = c.expand && c.expand.offset_time !== undefined ? num(c.expand.offset_time) : -1;
        text = trim(txt(c.common && isObj(c.common.content) ? c.common.content.text : ''));
        if (off < 0 || !text) continue;
        var stat = isObj(c.stat) ? c.stat : {};
        var action = isObj(c.user_action) ? c.user_action : {};
        var content = c.common && isObj(c.common.content) ? c.common.content : {};
        var color = txt(content.color);
        if (color.length !== 7 || color.charAt(0) !== '#') color = '#FFFFFF';
        var base = c.common && c.common.user_info && c.common.user_info.base_info && isObj(c.common.user_info.base_info) ? c.common.user_info.base_info : {};
        var itemId = txt(c.comment_id);
        var dedupe = itemId || ('t' + off + '|' + text);
        if (seen[dedupe]) continue;
        seen[dedupe] = 1;
        items.push({
            id: itemId || dedupe, t: off / 1000, text: text, color: color, mode: 'scroll',
            like_count: num(stat.digg_count), liked: truthy(action.user_digg), user_name: trim(txt(base.user_name))
        });
    }
    items.sort(function (a, b) { return a.t - b.t; });
    var info = isObj(data.common_list_info) ? data.common_list_info : {};
    var extra = isObj(data.extra) ? data.extra : {};
    var window = {};
    if (info.cursor) { try { window = JSON.parse(String(info.cursor)); } catch (_) { window = {}; } }
    return { items: items, infoCursor: txt(info.cursor), hasMore: truthy(info.has_more), next: num(extra.next_query_danmaku_list_time), window: window };
}
function onCommentOrDanmaku(st, res) {
    var hosts = [HG_COMMENT_HOST];
    var reissue = function (s, h) {
        if (st.op === 'danmaku') return danmakuIssue(s, h);
        return commentIssue(s, h);
    };
    if (res.status !== 200 && res.status !== 0) return fail('upstream', 'comments request failed');
    var top = parseEnvelope(res.body);
    if (!top) return fail('upstream', 'invalid comments response');
    var code = envCode(top);
    if (code !== 0) return mapCode(code);
    var data = isObj(top.data) ? top.data : {};
    if (st.op === 'danmaku') {
        if (!isArr(data.data_list) && (st.dmEmptyRetries || 0) < 2) {
            st.dmEmptyRetries = (st.dmEmptyRetries || 0) + 1;
            return danmakuIssue(st, 0);
        }
        var page = danmakuParsePage(data);
        if (!isObj(st.dmSeen)) st.dmSeen = {};
        for (var di = 0; di < page.items.length; di++) {
            var dmItem = page.items[di];
            var dmKey = dmItem.id || ('t' + dmItem.t + '|' + dmItem.text);
            if (st.dmSeen[dmKey]) continue;
            st.dmSeen[dmKey] = 1;
            st.dmItems.push(dmItem);
        }
        st.dmPages = (st.dmPages || 0) + 1;
        var cur = st.dmCur;
        var nextStart = page.next;
        if ((!nextStart || nextStart <= cur.t) && page.window && page.window.end_offset_time !== undefined) {
            var winNext = num(page.window.end_offset_time) + 1;
            if (winNext > cur.t) nextStart = winNext;
        }
        var canNext = page.items.length > 0 && page.hasMore && page.infoCursor && page.infoCursor !== cur.n &&
            nextStart > cur.t && nextStart < cur.d;
        // Hosts advertising cursor support get one window immediately and merge
        // later windows in the background; legacy hosts still receive all pages.
        var pagesPerCall = truthy(st.args.__danmaku_cursor) ? 1 : HG_DANMAKU_MAX_PAGES;
        if (canNext && st.dmPages < pagesPerCall) {
            st.dmCur = { e: cur.e, d: cur.d, t: nextStart, n: page.infoCursor };
            return danmakuIssue(st, 0);
        }
        var all = st.dmItems.slice();
        all.sort(function (a, b) { return a.t - b.t; });
        var nextCursor = canNext
            ? hgEncCursor('m1.', { e: cur.e, d: cur.d, t: nextStart, n: page.infoCursor }) : '';
        return ok({
            items: all, next: nextCursor, next_cursor: nextCursor, has_more: canNext,
            source: 'hongguo', notice: ''
        });
    }
    var isReply = st.op === 'comments_reply';
    var listKey = isReply ? 'reply_list' : 'data_list';
    if (!isArr(data[listKey]) && (st.cmEmptyRetries || 0) < 2) {
        st.cmEmptyRetries = (st.cmEmptyRetries || 0) + 1;
        return reissue(st, 0);
    }
    return ok(commentPageParse(data, isReply, trim(txt(st.args.cursor)), !!st.commentSeries));
}

function hgCachedDevice(st, args) {
    if (!args || !isObj(args.__device)) return;
    var c = args.__device, d = st.d;
    if (!txt(c.DeviceID) || !txt(c.InstallID)) return;
    var keys = ['DeviceID', 'InstallID', 'DeviceToken', 'KlinkEGDI', 'TTReq', 'CDID', 'OpenUDID',
        'ClientUDID', 'OAID', 'ReqID', 'Channel', 'DeviceBrand', 'DeviceModel', 'DeviceType',
        'OSVersion', 'OSAPI', 'Resolution', 'DisplayRes', 'DPI', 'Build', 'StoreRegion', 'StoreRegionSrc'];
    for (var i = 0; i < keys.length; i++) {
        var k = keys[i];
        if (c[k] !== undefined && c[k] !== null) d[k] = String(c[k]);
    }
    st.cached = true;
}
/* ---------------------------------------------------------------- source-defined login */
var HGA_PASSPORT_BASE = 'https://hongguoduanju.com';
var HGA_PASSPORT_AID = '513755';
var HGA_HGLOGIN_BASE = 'https://hglogin.8a5.cn';
var HGA_PASSPORT_UA = 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36';
var HGA_WEB_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';
var HGA_SESSION_COOKIES = ['sessionid', 'sessionid_ss', 'sid_tt', 'sid_guard', 'sid_ucp_v1', 'ssid_ucp_v1', 'tt_sessionid'];
var HGA_AUTH_COOKIES = ['sessionid', 'sessionid_ss', 'sid_tt', 'sid_guard', 'sid_ucp_v1', 'ssid_ucp_v1', 'tt_sessionid',
    'uid_tt', 'uid_tt_ss', 'passport_csrf_token', 'passport_auth_status', 'passport_auth_status_ss'];
var hgaQrAttempts = {};
var hgaQrOrder = [];

function hgaHeader(res, name) {
    var headers = isObj(res.headers) ? res.headers : {};
    var wanted = String(name).toLowerCase();
    for (var key in headers) {
        if (Object.prototype.hasOwnProperty.call(headers, key) && String(key).toLowerCase() === wanted) {
            return txt(headers[key]);
        }
    }
    return '';
}

function hgaValidHeaderToken(v) {
    if (!v || v.length > 8192) return false;
    for (var i = 0; i < v.length; i++) {
        var c = v.charCodeAt(i);
        if (c <= 32 || c > 126 || c === 59) return false;
    }
    return true;
}

function hgaValidCookieName(v) {
    return /^[A-Za-z0-9_-]{1,128}$/.test(v);
}

function hgaHostKey(host) {
    var h = trim(txt(host)).toLowerCase().replace(/\.+$/, '');
    if (h === 'hongguoduanju.com' || (/\.hongguoduanju\.com$/i.test(h))) return 'hongguoduanju.com';
    if (h === 'snssdk.com' || h === 'security.snssdk.com') return 'security.snssdk.com';
    return h;
}

function hgaDomainKey(host, domainAttr) {
    var h = trim(txt(host)).toLowerCase().replace(/\.+$/, '');
    if (!h) return '';
    var attr = trim(txt(domainAttr)).toLowerCase().replace(/^\.+/, '').replace(/\.+$/, '');
    if (!attr) return hgaHostKey(h);
    if (h !== attr && !(/\./i.test(h) && h.slice(-attr.length - 1) === '.' + attr)) return '';
    if (attr === 'hongguoduanju.com' || /\.hongguoduanju\.com$/i.test(attr)) return 'hongguoduanju.com';
    if (attr === 'snssdk.com' || attr === 'security.snssdk.com') return 'security.snssdk.com';
    if (/\.snssdk\.com$/i.test(attr)) return attr;
    return h;
}

function hgaCaptureCookies(jar, res, host) {
    if (!isObj(jar)) return;
    var raw = hgaHeader(res, 'set-cookie');
    if (!raw) return;
    var lines = raw.split('\n');
    for (var i = 0; i < lines.length; i++) {
        var line = trim(lines[i]);
        if (!line) continue;
        var parts = line.split(';');
        var first = parts[0];
        var eq = first.indexOf('=');
        if (eq <= 0) continue;
        var name = trim(first.slice(0, eq));
        var value = trim(first.slice(eq + 1));
        if (!hgaValidCookieName(name) || !hgaValidHeaderToken(value)) continue;
        var domainAttr = '';
        for (var j = 1; j < parts.length; j++) {
            var attr = trim(parts[j]);
            if (attr.length > 7 && attr.slice(0, 7).toLowerCase() === 'domain=') {
                domainAttr = attr.slice(7);
            }
        }
        var key = hgaDomainKey(host, domainAttr);
        if (!key) continue;
        if (!isObj(jar[key])) jar[key] = {};
        jar[key][name] = value;
    }
}

function hgaCookieHeader(jar, host) {
    if (!isObj(jar)) return '';
    var h = trim(txt(host)).toLowerCase().replace(/\.+$/, '');
    var out = [];
    for (var key in jar) {
        if (!Object.prototype.hasOwnProperty.call(jar, key)) continue;
        var match = h === key || h.slice(-key.length - 1) === '.' + key ||
            (key === 'hongguoduanju.com' && (/\.hongguoduanju\.com$/i.test(h)));
        if (!match || !isObj(jar[key])) continue;
        for (var name in jar[key]) {
            if (!Object.prototype.hasOwnProperty.call(jar[key], name)) continue;
            var value = jar[key][name];
            if (hgaValidCookieName(name) && hgaValidHeaderToken(value)) out.push(name + '=' + value);
        }
    }
    return out.join('; ');
}

function hgaCookieValue(jar, key, name) {
    if (!isObj(jar) || !isObj(jar[key])) return '';
    return txt(jar[key][name]);
}

function hgaSessionToken(jar) {
    for (var i = 0; i < 4; i++) {
        var name = ['sessionid', 'sessionid_ss', 'sid_tt', 'sid_guard'][i];
        var value = trim(hgaCookieValue(jar, 'hongguoduanju.com', name));
        if (value) return value;
    }
    return '';
}

function hgaSanitizeCookieHeader(raw) {
    var parts = txt(raw).replace(/[\r\n\x00-\x1f\x7f]/g, '').split(';');
    var out = [];
    for (var i = 0; i < parts.length; i++) {
        var text = trim(parts[i]);
        var eq = text.indexOf('=');
        if (eq <= 0) continue;
        var name = trim(text.slice(0, eq));
        var value = trim(text.slice(eq + 1));
        if (!hgaValidCookieName(name) || !hgaValidHeaderToken(value)) continue;
        out.push(name + '=' + value);
    }
    var joined = out.join('; ');
    return joined.length > 8192 ? '' : joined;
}

function hgaBuildAuth(jar, xToken) {
    var names = [];
    for (var i = 0; i < HGA_AUTH_COOKIES.length; i++) {
        var name = HGA_AUTH_COOKIES[i];
        var value = hgaCookieValue(jar, 'hongguoduanju.com', name);
        if (hgaValidHeaderToken(value)) names.push(name);
    }
    names.sort();
    var hasSession = false;
    for (var j = 0; j < names.length; j++) {
        if (HGA_SESSION_COOKIES.indexOf(names[j]) >= 0) hasSession = true;
    }
    var token = trim(txt(xToken));
    if (!hgaValidHeaderToken(token)) token = hgaSessionToken(jar);
    if (!token && !hasSession) return null;
    var parts = [];
    for (var k = 0; k < names.length; k++) {
        parts.push(names[k] + '=' + hgaCookieValue(jar, 'hongguoduanju.com', names[k]));
    }
    return { cookie: parts.join('; '), token: token };
}

function hgaTrustedHost(host) {
    var h = trim(txt(host)).toLowerCase().replace(/\.+$/, '');
    if (!h) return false;
    if (h === 'hongguoduanju.com' || /\.hongguoduanju\.com$/i.test(h)) return true;
    if (h === 'snssdk.com' || /\.snssdk\.com$/i.test(h)) return true;
    if (h === 'fqnovel.com' || /\.fqnovel\.com$/i.test(h)) return true;
    return false;
}

function hgaParseUrl(raw) {
    var m = /^https:\/\/([^\/?#]+)([^?#]*)/i.exec(trim(txt(raw)));
    if (!m) return null;
    var authority = m[1];
    if (authority.indexOf('@') >= 0) return null;
    var host = authority.toLowerCase();
    if (host.indexOf(':') >= 0) return null;
    return { host: host, path: m[2] || '/' };
}

function hgaResolveUrl(base, raw) {
    var value = trim(txt(raw));
    if (!value) return '';
    if (/^https:\/\//i.test(value)) return value;
    if (value.slice(0, 2) === '//') return 'https:' + value;
    var baseParts = hgaParseUrl(base);
    if (!baseParts) return '';
    var origin = 'https://' + baseParts.host;
    if (value.charAt(0) === '/') return origin + value;
    if (value.indexOf('?') === 0) return origin + baseParts.path + value;
    if (value.indexOf('#') === 0) return '';
    var dir = baseParts.path.replace(/[^\/]*$/, '');
    return origin + dir + value;
}

function hgaPassportUrl(endpoint, token, jar) {
    var url = HGA_PASSPORT_BASE + '/passport/web/' + endpoint + '/' +
        '?aid=' + HGA_PASSPORT_AID +
        '&next=' + encodeURIComponent(HGA_PASSPORT_BASE + '/') +
        '&language=zh&is_from_ttaccountsdk=1&passport_jssdk_version=3.4.10' +
        '&passport_jssdk_type=normal&account_sdk_source=web';
    if (token) url += '&token=' + encodeURIComponent(String(token));
    return url;
}

function hgaPassportHeaders(jar, host) {
    var headers = {
        'User-Agent': HGA_PASSPORT_UA,
        'Origin': HGA_PASSPORT_BASE,
        'Referer': HGA_PASSPORT_BASE + '/',
        'Accept': 'application/json, text/javascript'
    };
    var cookie = hgaCookieHeader(jar, host);
    if (cookie) headers['Cookie'] = cookie;
    var csrf = hgaCookieValue(jar, 'hongguoduanju.com', 'passport_csrf_token');
    if (csrf) headers['x-tt-passport-csrf-token'] = csrf;
    return headers;
}

function hgaHttpStep(st, method, url, headers, body) {
    var req = { method: method, url: url, headers: headers || {}, follow_redirects: false };
    if (body !== undefined && body !== null) req.body = body;
    return { type: 'http', request: req, state: st };
}

function hgaQrExpiry(raw) {
    var value = num(raw);
    var now = nowSec();
    if (value > 1000000000) return value;
    if (value > 0) return now + Math.min(value, 600);
    return now + 180;
}

function hgaQrCopywriting(raw) {
    var text = trim(txt(raw));
    if (!text) return '';
    try {
        var parsed = JSON.parse(text);
        if (isObj(parsed) && trim(txt(parsed.desc))) return txt(parsed.desc);
    } catch (_) {}
    return text;
}

function hgaStartPassport(st, endpoint, token, host) {
    return hgaHttpStep(st, 'GET', hgaPassportUrl(endpoint, token, st.cookies),
        hgaPassportHeaders(st.cookies, host));
}

function hgaParseTop(res) {
    var top = null;
    try { top = JSON.parse(res.body); } catch (_) { return null; }
    if (!isObj(top)) return null;
    var data = isObj(top.data) ? top.data : null;
    if (!data) return null;
    if (data.captcha !== undefined && data.captcha !== null && data.captcha !== false &&
        txt(data.captcha).length > 0) return { error: 'captcha' };
    var code = num(data.error_code);
    if (!code) code = num(top.code);
    if (code === 2035) return { expired: true };
    if (code !== 0) return { error: code };
    return { data: data };
}

function hgaFinishQr(st, jar, xToken) {
    var auth = hgaBuildAuth(jar, xToken);
    if (!auth) return fail('upstream', '官网尚未下发登录态，请重新登录');
    delete hgaQrAttempts[st.id];
    return ok({ status: 'confirmed', description: '登录成功', auth: auth });
}

function hgAuthStart(operation, args) {
    if (operation === 'auth_qr_create') {
        var stCreate = { op: operation, stage: 'x_auth_qr_create', cookies: {} };
        return hgaStartPassport(stCreate, 'get_qrcode', '', 'hongguoduanju.com');
    }
    if (operation === 'auth_qr_poll') {
        var id = trim(txt(args.token));
        var attempt = id && Object.prototype.hasOwnProperty.call(hgaQrAttempts, id) ? hgaQrAttempts[id] : null;
        if (!attempt) return ok({ status: 'expired', description: '二维码已过期' });
        var stPoll = { op: operation, stage: 'x_auth_qr_poll', id: id, ticket: attempt.token, cookies: attempt.cookies, xToken: '' };
        return hgaStartPassport(stPoll, 'check_qrconnect', attempt.token, 'hongguoduanju.com');
    }
    if (operation === 'auth_browser_create') {
        var stCreateBrowser = { op: operation, stage: 'x_auth_browser_create' };
        return hgaHttpStep(stCreateBrowser, 'POST', HGA_HGLOGIN_BASE + '/api/session', {
            'Accept': 'application/json',
            'User-Agent': 'FreePlayer',
            'Content-Type': 'application/json'
        }, JSON.stringify({ return_url: 'freeplayer://login' }));
    }
    if (operation === 'auth_browser_poll') {
        var sid = trim(txt(args.session_id));
        if (!sid || sid.length > 512 || /[^A-Za-z0-9._~-]/.test(sid)) {
            return fail('bad_request', '缺少登录会话');
        }
        var stPollBrowser = { op: operation, stage: 'x_auth_browser_poll', session_id: sid };
        return hgaHttpStep(stPollBrowser, 'GET', HGA_HGLOGIN_BASE + '/api/session/' + encodeURIComponent(sid), {
            'Accept': 'application/json',
            'User-Agent': 'FreePlayer'
        });
    }
    if (operation === 'auth_sms_send' || operation === 'auth_sms_submit') {
        return fail('unsupported', '当前源未启用短信验证码登录');
    }
    return fail('unsupported', 'operation is not supported');
}

function hgaRedirectStep(st) {
    var parts = hgaParseUrl(st.target);
    if (!parts) return null;
    var headers = {
        'User-Agent': HGA_PASSPORT_UA,
        'Referer': HGA_PASSPORT_BASE + '/',
        'Accept': 'application/json, text/javascript, */*'
    };
    var cookie = hgaCookieHeader(st.cookies, parts.host);
    if (cookie) headers['Cookie'] = cookie;
    return hgaHttpStep(st, 'GET', st.target, headers);
}

function hgaContinueQrRedirect(st, res) {
    hgaCaptureCookies(st.cookies, res, hgaParseUrl(st.target).host);
    var token = hgaHeader(res, 'x-tt-token');
    if (hgaValidHeaderToken(token)) st.xToken = token;
    var status = num(res.status);
    if (status >= 300 && status < 400) {
        if (st.hops >= 6) return fail('upstream', '登录确认跳转次数过多');
        var location = hgaHeader(res, 'location');
        var next = hgaResolveUrl(st.target, location);
        var parsed = hgaParseUrl(next);
        if (!parsed || !hgaTrustedHost(parsed.host)) return fail('upstream', '登录确认跳转无效');
        st.target = next;
        st.hops = (st.hops || 0) + 1;
        return hgaRedirectStep(st);
    }
    if (status !== 200) return fail('upstream', '登录确认失败（HTTP ' + status + '）');
    return hgaFinishQr(st, st.cookies, st.xToken);
}

function hgAuthResume(st, res) {
    if (!isObj(res)) return fail('bad_request', 'invalid auth response');
    if (st.stage === 'x_auth_qr_create') {
        hgaCaptureCookies(st.cookies, res, 'hongguoduanju.com');
        if (num(res.status) !== 200) return fail('upstream', '扫码登录服务暂时不可用，请稍后重试');
        var top = hgaParseTop(res);
        if (!top || !top.data) {
            if (top && top.expired) return ok({ status: 'expired', description: '二维码已过期' });
            return fail('upstream', top && top.error === 'captcha' ? '官网要求额外安全验证，请稍后刷新二维码' :
                '扫码登录服务返回异常，请刷新二维码');
        }
        var ticket = txt(top.data.token);
        var image = txt(top.data.qrcode);
        if (!ticket || !image) return fail('upstream', '扫码登录服务没有返回有效二维码，请刷新');
        var id = 'qr' + nowSec().toString(16) + Math.floor(Math.random() * 0x7fffffff).toString(16);
        hgaQrAttempts[id] = { token: ticket, cookies: st.cookies };
        hgaQrOrder.push(id);
        while (hgaQrOrder.length > 8) delete hgaQrAttempts[hgaQrOrder.shift()];
        if (!/^data:/i.test(image) && !/^https?:\/\//i.test(image)) image = 'data:image/png;base64,' + image;
        return ok({
            token: id,
            image: image,
            expire_at: hgaQrExpiry(top.data.expire_time),
            copywriting: hgaQrCopywriting(top.data.copywriting)
        });
    }
    if (st.stage === 'x_auth_qr_poll') {
        hgaCaptureCookies(st.cookies, res, 'hongguoduanju.com');
        if (num(res.status) !== 200) return fail('upstream', '扫码登录服务暂时不可用，请稍后重试');
        var topPoll = hgaParseTop(res);
        if (!topPoll || !topPoll.data) {
            if (topPoll && topPoll.expired) {
                delete hgaQrAttempts[st.id];
                return ok({ status: 'expired', description: '二维码已过期' });
            }
            return fail('upstream', topPoll && topPoll.error === 'captcha' ? '官网要求额外安全验证，请稍后刷新二维码' :
                '扫码登录服务返回异常，请刷新二维码');
        }
        var data = topPoll.data;
        var status = trim(txt(data.status)).toLowerCase();
        if (status === '1' || status === 'new') return ok({ status: 'new', description: '等待扫码…' });
        if (status === '2' || status === 'scanned') return ok({ status: 'scanned', description: '已扫码，请在手机上确认' });
        if (status === '4') {
            var nextToken = txt(data.token);
            if (nextToken && hgaQrAttempts[st.id]) hgaQrAttempts[st.id].token = nextToken;
            return ok({ status: 'expired', description: '二维码已刷新，请重新获取' });
        }
        if (status === '5' || status === 'expired') {
            delete hgaQrAttempts[st.id];
            return ok({ status: 'expired', description: '二维码已过期' });
        }
        if (status === '6' || status === 'cancelled' || status === 'canceled' ||
            status === 'rejected' || status === 'refused' || status === 'refuse') {
            delete hgaQrAttempts[st.id];
            return ok({ status: 'cancelled', description: '已取消登录' });
        }
        if (status === '3' || status === 'confirmed') {
            var redirect = txt(data.redirect_url);
            if (redirect) {
                var resolved = hgaResolveUrl(HGA_PASSPORT_BASE + '/', redirect);
                var parsed = hgaParseUrl(resolved);
                if (!parsed || !hgaTrustedHost(parsed.host)) return fail('upstream', '扫码登录的授权地址无效');
                st.stage = 'x_auth_qr_redirect';
                st.target = resolved;
                st.hops = 0;
                st.xToken = '';
                return hgaRedirectStep(st);
            }
            return hgaFinishQr(st, st.cookies, '');
        }
        return fail('upstream', '扫码登录状态异常，请刷新二维码');
    }
    if (st.stage === 'x_auth_qr_redirect') return hgaContinueQrRedirect(st, res);
    if (st.stage === 'x_auth_browser_create') {
        if (num(res.status) < 200 || num(res.status) >= 300) return fail('upstream', '创建浏览器登录会话失败');
        var created = null;
        try { created = JSON.parse(res.body); } catch (_) {}
        if (!isObj(created)) return fail('upstream', '创建浏览器登录会话失败：响应格式异常');
        var sessionId = txt(created.session_id);
        var loginUrl = txt(created.login_url);
        if (!sessionId || !loginUrl) return fail('upstream', '登录服务没有返回有效会话');
        return ok({
            session_id: sessionId,
            login_url: loginUrl,
            status: txt(created.status) || 'new',
            expire_at: num(created.expire_at)
        });
    }
    if (st.stage === 'x_auth_browser_poll') {
        if (num(res.status) < 200 || num(res.status) >= 300) return fail('upstream', '查询浏览器登录会话失败');
        var poll = null;
        try { poll = JSON.parse(res.body); } catch (_) {}
        if (!isObj(poll)) return fail('upstream', '查询浏览器登录会话失败：响应格式异常');
        var bStatus = txt(poll.status);
        var bDesc = txt(poll.description) || txt(poll.error);
        var bUser = isObj(poll.user) ? poll.user : {};
        var userId = txt(bUser.user_id);
        var userName = txt(bUser.user_name);
        var avatar = txt(bUser.avatar);
        if (bStatus !== 'confirmed') {
            return ok({ status: bStatus, description: bDesc, user: { user_id: userId, user_name: userName, avatar: avatar } });
        }
        var cookie = txt(poll.cookie_header) || txt(poll.cookie);
        if (!cookie && isArr(poll.cookies)) {
            var parts = [];
            for (var i = 0; i < poll.cookies.length; i++) {
                var item = poll.cookies[i];
                if (!isObj(item)) continue;
                var name = trim(txt(item.name));
                var value = trim(txt(item.value));
                if (hgaValidCookieName(name) && hgaValidHeaderToken(value)) parts.push(name + '=' + value);
            }
            cookie = parts.join('; ');
        }
        cookie = hgaSanitizeCookieHeader(cookie);
        if (!cookie) return fail('upstream', '登录成功但登录服务未返回 Cookie');
        return ok({
            status: 'confirmed',
            description: bDesc || '登录成功',
            auth: { cookie: cookie, token: '', user_id: userId, user_name: userName, avatar: avatar },
            user: { user_id: userId, user_name: userName, avatar: avatar }
        });
    }
    return fail('upstream', 'unexpected auth state');
}

/* ---------------------------------------------------------------- start/resume */
function startInner(operation, args) {
    if (!isObj(args)) return fail('bad_request', 'invalid operation arguments');
    if (operation.indexOf('auth_') === 0) return hgAuthStart(operation, args);
    if (operation !== 'search' && operation !== 'detail' && operation !== 'episodes' && operation !== 'play' &&
        !Object.prototype.hasOwnProperty.call(HG_EXT_OPS, operation)) {
        return fail('unsupported', 'operation is not supported');
    }
    if (operation === 'emojis') return ok({ map: HG_EMOJI_MAP });
    var st = { op: operation, args: args, d: newDevice(), rot: 0, stage: 'register' };
    if (operation !== 'play' && isObj(args.__auth)) {
        var ac = trim(txt(args.__auth.cookie).replace(/[\r\n\x00-\x1f\x7f]/g, ''));
        var at = trim(txt(args.__auth.token));
        var au = trim(txt(args.__auth.user_id) || txt(args.__auth.userId));
        if (ac.length > 8192) ac = ac.slice(0, 8192);
        if (at.length > 8192 || /[\s;\x00-\x1f\x7f]/.test(at)) at = '';
        if (au.length > 128 || !/^[0-9A-Za-z_.-]+$/.test(au)) au = '';
        if (ac || at) {
            st.auth = { cookie: ac, token: at };
            if (au) st.auth.user_id = au;
        }
    }
    hgCachedDevice(st, args);
    if (operation === 'search') {
        if (!validText(args.q, 256)) return fail('bad_request', 'invalid search query');
        if (!validCursor(args.cursor === undefined ? '' : args.cursor, 512)) return fail('bad_request', 'invalid cursor');
        var limit = num(args.limit);
        if (limit < 1 || limit > 50) limit = 20;
        var selectedFilter = hgSearchFilter(args.filter);
        if (selectedFilter === null) return fail('bad_request', 'invalid search filter');
        st.q = trim(args.q); st.cursor = args.cursor || ''; st.filter = selectedFilter;
        st.limit = limit; st.offset = 0; st.sid = ''; st.pb = '';
        st.items = []; st.seen = {}; st.pages = 0;
        var parts = String(st.cursor).split('|');
        st.offset = num(parts[0]);
        st.sid = parts.length > 1 ? parts[1] : '';
        st.pb = parts.length > 2 ? parts[2] : '';
        if (st.offset < 0) return fail('bad_request', 'invalid cursor');
    } else if (operation === 'detail' || operation === 'episodes') {
        if (!validText(args.item_id, 128)) return fail('bad_request', 'invalid item ID');
        st.itemId = args.item_id;
        if (operation === 'episodes') {
            var epCur = args.cursor === undefined || args.cursor === null ? '' : String(args.cursor);
            if (!validCursor(epCur, 512) || (epCur !== '' && !/^[0-9]+$/.test(epCur))) return fail('bad_request', 'invalid cursor');
            st.cursor = epCur;
        }
    } else if (operation === 'play') {
        if (!validText(args.item_id, 128) || !validText(args.episode_id, 128)) return fail('bad_request', 'invalid play request');
        if (args.quality !== undefined && args.quality !== null && typeof args.quality !== 'string') return fail('bad_request', 'invalid quality');
        var mh = num(args.max_height);
        if (mh < 0 || mh > 4320) return fail('bad_request', 'invalid max height');
        st.itemId = args.item_id; st.episodeId = args.episode_id;
        st.nextEp = ''; st.durationMs = 0;
        if (args.content_type !== undefined && args.content_type !== null) st.ct = trim(txt(args.content_type));
        if (st.ct === '1003') {
            st.albumMode = 'play';
            return st.cached ? albumDetailIssue(st, 0) : hgRegisterStep(st, st.d);
        }
    } else {
        var extErr = hgStartExt(st);
        if (extErr) return extErr;
        if (st.cached) return hgIssueExt(st);
        return hgRegisterStep(st, st.d);
    }
    if (st.cached) {
        if (operation === 'search') return issueSearch(st, 0);
        if (operation === 'detail' || operation === 'episodes') return issueDetail(st, false, 0);
        if (operation === 'play') {
            if (st.ct) return issuePlay(st, st.ct, 0);
            if (st.args.preview) return issuePlay(st, '1004', 0);
            return issueDetail(st, false, 0);
        }
    }
    return hgRegisterStep(st, st.d);
}

function resumeInner(state, response) {
    if (!isObj(state) || !isObj(response)) return fail('bad_request', 'invalid step state');
    var st = state, res = response;
    if (st.stage && st.stage.indexOf('x_auth_') === 0) return hgAuthResume(st, res);
    if (st.stage === 'register') {
        if (res.status !== 200) return fail('upstream', 'device registration failed');
        var d;
        try { d = hgParseRegister(res.body); } catch (_) { return fail('upstream', 'device registration failed'); }
        st.d.DeviceID = d.DeviceID; st.d.InstallID = d.InstallID;
        st.d.DeviceToken = d.DeviceToken; st.d.KlinkEGDI = d.KlinkEGDI;
        if (st.albumMode === 'play' && st.op === 'play' && st.ct === '1003') return albumDetailIssue(st, 0);
        if (HG_EXT_OPS[st.op]) return hgIssueExt(st);
        if (st.op === 'search') return issueSearch(st, 0);
        if (st.op === 'detail' || st.op === 'episodes') return issueDetail(st, false, 0);
        if (st.ct) return issuePlay(st, st.ct, 0);
        if (st.args.preview) return issuePlay(st, '1004', 0);
        return issueDetail(st, false, 0);
    }
    if (st.stage && st.stage.indexOf('x_') === 0) return hgResumeExt(st, res);
    if (st.stage === 'search') return onSearch(st, res);
    if (st.stage === 'detail' || st.stage === 'episodes' || st.stage === 'play_detail') return onDetail(st, res);
    if (st.stage === 'play') return onPlay(st, res);
    if (st.stage === 'play_fallback') {
        var fbDecodable = null, fbOriginal = st.fbUndecodable || null;
        if (res.status === 200 || res.status === 0) {
            var top = parseEnvelope(res.body);
            if (top && envCode(top) === 0) {
                var data = isObj(top.video_info) ? top.video_info.data : null;
                if (typeof data === 'string') { try { data = JSON.parse(data); } catch (_) { data = null; } }
                var fbModel = isObj(data) ? (data.video_model !== undefined ? data.video_model : data) : null;
                if (typeof fbModel === 'string') { try { fbModel = JSON.parse(fbModel); } catch (_) { fbModel = null; } }
                if (!isObj(fbModel) && isObj(data) && isObj(data[st.episodeId])) {
                    fbModel = data[st.episodeId].video_model || data[st.episodeId];
                    if (typeof fbModel === 'string') { try { fbModel = JSON.parse(fbModel); } catch (_) { fbModel = null; } }
                }
                if (isObj(fbModel)) {
                    var fbPlan = planFromModel(st, fbModel);
                    if (fbPlan.type === 'result' && (st.args.preview || hasDecodableStreams(fbPlan.data.streams))) {
                        markLaneSuccess(st.lane);
                        return fbPlan;
                    }
                    if (fbPlan.type === 'result') fbDecodable = fbPlan.data;
                }
            }
        }
        if (fbOriginal) return ok(fbOriginal);
        if (fbDecodable) return ok(fbDecodable);
        return planFromModel(st, st.fbModel);
    }
    return fail('upstream', 'unexpected source state');
}

function start(operation, args) {
    var result = startInner(operation, args);
    if (result && result.type === 'http' && isObj(result.state)) result.state.httpCount = 1;
    if (result && result.type === 'parallel' && isObj(result.state)) {
        var n = isArr(result.requests) ? result.requests.length : 0;
        result.state.httpCount = n;
    }
    return result;
}
function resume(state, response) {
    var answered = isObj(state) && typeof state.httpCount === 'number' ? state.httpCount : 1;
    var result = resumeInner(state, response);
    if (result && result.type === 'http') {
        if (answered >= 24) {
            return fail('upstream', 'source request budget reached');
        }
        var nextCount = answered + 1;
        if (isObj(state)) state.httpCount = nextCount;
        if (isObj(result.state) && result.state !== state) result.state.httpCount = nextCount;
    } else if (result && result.type === 'parallel') {
        var batch = isArr(result.requests) ? result.requests.length : 0;
        if (!batch || answered + batch > 24) return fail('upstream', 'source request budget reached');
        var totalCount = answered + batch;
        if (isObj(state)) state.httpCount = totalCount;
        if (isObj(result.state) && result.state !== state) result.state.httpCount = totalCount;
    }
    return result;
}

return {
    manifest: { id: SOURCE_ID, name: '红果免费短剧（V2）', protocol: '2', version: '1.0.5',
    short_drama: true,
    feed_snapshot: false,
    comments: { detail_kind: 'review', requires_episode: true, episode_scoped_like: true },
    auth: { required: false, methods: ['qrcode', 'browser'] },
    policy: {
        origins: [
            'https://log5-applog-lq.fqnovel.com',
            'https://api5-normal-lq.fqnovel.com',
            'https://api5-normal-lf.fqnovel.com',
            'https://api5-normal-hl.fqnovel.com',
            'https://api3-normal-lq.fqnovel.com',
            'https://reading.snssdk.com',
            'https://api5-normal-sinfonlinea.fqnovel.com',
            'https://api5-normal-sinfonlineb.fqnovel.com',
            'https://api5-normal-sinfonlinec.fqnovel.com',
            'https://hongguoduanju.com',
            'https://hglogin.8a5.cn'
        ],
        headers: [
            'user-agent', 'cookie', 'accept', 'accept-language', 'accept-encoding', 'referer', 'origin',
            'content-type', 'content-encoding', 'x-helios', 'x-medusa', 'x-gorgon', 'x-argus', 'x-ladon',
            'x-khronos', 'x-tt-token', 'x-tt-passport-csrf-token', 'x-ss-stub', 'log-encode-type',
            'sdk-version', 'passport-sdk-version', 'x-vc-bdturing-sdk-version', 'x-ss-dp',
            'x-xs-from-web', 'x-ss-req-ticket', 'comment-source', 'server-channel', 'lc',
            'x-reading-request'
        ],
        media_domains: ['qznovelvod.com'],
        request_domains: ['snssdk.com', 'fqnovel.com', 'bytedance.com', 'bytevcloudapi.com', 'toutiaoapi.com',
            'hongguoduanju.com', 'hglogin.8a5.cn']
    },
    ui: { default_page: 'home.feed', home_tabs: [
        { key: 'recommend', title: '推荐', channel: '' },
        { key: 'live', title: '真人剧', channel: 'live' },
        { key: 'comic', title: '漫剧', channel: 'comic' },
        { key: 'follow', title: '关注', channel: 'follow' }
    ] }, capabilities: [
        'search', 'detail', 'episodes', 'play',
        'feed', 'hero', 'suggest', 'rank', 'rank_meta', 'new', 'calendar',
        'category', 'category_meta', 'album', 'related', 'comments', 'comments_reply', 'danmaku',
        'hot_search', 'person', 'person_works', 'search_filter', 'auth', 'related_works',
        'like', 'favorite', 'follow', 'reserve', 'history', 'progress', 'share',
        'comments_like', 'comments_delete', 'danmaku_send', 'emoticons', 'emojis', 'report', 'upload_picture', 'download'
    ] },
    start: start,
    resume: resume
};
}());
