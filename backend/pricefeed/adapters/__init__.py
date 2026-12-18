from . import amazon_creators, apple_store, awin, keepa, merchant_feed, structured_data

ADAPTERS = {m.TYPE: m for m in (amazon_creators, apple_store, keepa, awin, merchant_feed, structured_data)}
