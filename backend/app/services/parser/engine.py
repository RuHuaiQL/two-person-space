import re
from unicodedata import normalize

from app.schemas import RawEventCreate
from app.services.parser import alipay, banks, wechat
from app.services.parser.base import ParseResult, ParsedTransaction

WALLET_CHANNELS = {"alipay", "wechat"}
BANK_PACKAGES = {
    "com.android.bankabc": "abc",
    "com.chinamworld.main": "ccb",
    "cmb.pb": "cmb",
    "com.cmbchina.ccd.pluto.cmbactivity": "cmb",
    "com.fjnx.mobilebank": "fjnx",
    "com.yitong.fjnx.mbank": "fjnx",
}
NON_TRANSACTION = re.compile(r"验证码|动态密码|营销|退订|余额不足(?:提醒)?")


def parse_event(event: RawEventCreate) -> ParseResult:
    message = normalize("NFKC", event.raw_text)
    sender = normalize("NFKC", event.sender or "")
    package = (event.package_name or "").casefold()
    if event.source_type == "sms":
        channel = banks.channel_for_sms(sender, message)
    elif package == "com.tencent.mm" and ("微信支付" in sender or "微信支付" in message):
        channel = "wechat"
    elif package == "com.eg.android.alipaygphone":
        channel = "alipay"
    else:
        channel = BANK_PACKAGES.get(package)

    if channel == "wechat":
        movement = wechat.parse(message)
    elif channel == "alipay":
        movement = alipay.parse(message)
    elif channel in banks.BANKS:
        movement = banks.parse(message, channel)
    else:
        movement = None

    if movement is not None:
        return ParseResult(channel, "parsed", ParsedTransaction(
            movement.amount_cents, movement.direction, movement.merchant, movement.account_name,
            movement.card_last4, event.captured_at, movement.category_hint,
        ))
    if channel is None or NON_TRANSACTION.search(f"{sender}\n{message}"):
        return ParseResult(channel, "ignored")
    return ParseResult(channel, "failed", error="No supported movement and amount found")
