import re

from app.services.parser.base import MONEY_AFTER, TRANSFER, Movement, cents, movement_text
from app.schemas import Direction

# Channel key, account display name, official sender and common signature.
BANKS = {
    "abc": ("中国农业银行", "95599", r"中国农业银行|农业银行|农行"),
    "ccb": ("建设银行", "95533", r"中国建设银行|建设银行|建行"),
    "cmb": ("招商银行", "95555", r"招商银行|招行"),
    "fjnx": ("福建农信", "96336", r"福建农信|福建农村信用社"),
}
BANK_MOVEMENT = re.compile(
    r"(?P<transfer>" + TRANSFER + r")(?:成功|完成)?"
    r"|(?P<income>代发工资(?:收入)?|工资(?:入账|收入)?|存入|转入|收入|入[账帐]|到[账帐])"
    r"|(?P<expense>快捷支付|消费(?:交易)?|支取|转出|支出|扣款|取现|付款|支付)"
)
BANK_AMOUNT = re.compile(MONEY_AFTER)
CARD_TAIL = re.compile(r"(?:尾号(?:为)?|(?:卡|账户|账号)\s*[*＊xX·-]*\s*)\s*([0-9]{4})(?![0-9])")
BANK_MERCHANT = re.compile(r"(?:在|通过)\s*([^,，。;；\n]{1,120}?)\s*(?:快捷支付|消费(?:交易)?|扣款|付款)")


def channel_for_sms(sender: str, message: str) -> str | None:
    for channel, (_, number, signature) in BANKS.items():
        if re.search(rf"(?<!\d){number}(?!\d)", sender) or re.search(rf"【(?:{signature})】|(?<!\d){number}(?!\d)", message):
            return channel
    return None


def parse(message: str, channel: str) -> Movement | None:
    message = movement_text(message)
    for movement in BANK_MOVEMENT.finditer(message):
        match = BANK_AMOUNT.match(message, movement.end())
        if not match or (amount := cents(match)) is None:
            continue
        direction: Direction = movement.lastgroup
        tail = CARD_TAIL.search(message)
        card = tail[1] if tail else None
        name = BANKS[channel][0]
        merchant = BANK_MERCHANT.search(message) if direction == "expense" else None
        if direction == "transfer":
            hint = "转账还款"
        elif direction == "income" and "工资" in message[:movement.end()]:
            hint = "工资收入"
        else:
            hint = None
        return Movement(amount, direction, merchant[1].strip() if merchant else None,
                        f"{name}({card})" if card else name, card, hint)
    return None
