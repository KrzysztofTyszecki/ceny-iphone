from . import amazon_creators, awin, keepa, merchant_feed, structured_data

ADAPTERS = {m.TYPE: m for m in (amazon_creators, keepa, awin, merchant_feed, structured_data)}
