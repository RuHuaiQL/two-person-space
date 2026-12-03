from app.services.parser.base import Movement, parse_wallet


def parse(message: str) -> Movement | None:
    return parse_wallet(message, r"已支付|支付成功|支出|付款|支付", r"收款成功|已收款|已到账|已到帐|收款|收入", "支付宝")
