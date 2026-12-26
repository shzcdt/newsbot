import sqlite3
import unittest
from estimate_video import estimate
from tiktok_rights import load


class RcTests(unittest.TestCase):
    def test_rights(self):
        db=sqlite3.connect(":memory:")
        db.execute("CREATE TABLE media_assets(provider,external_id UNIQUE,caption,tags,seconds,hash,proof,rights_until,approved)")
        row=dict(id="12345",caption="demo",tags="demo",seconds=5,sha256="a"*64,proof="fixture",
                 until_ms=4102444800000,download=True,audio=True,telegram=True,publish=True)
        load(db,[row])
        self.assertEqual(0,db.execute("SELECT count(*) FROM media_assets").fetchone()[0])
        for bad in [dict(audio=False),dict(until_ms=1),dict(sha256="bad"),dict(download=False)]:
            with self.assertRaises(ValueError):
                load(db,[row,dict(row,**bad)],True)
        load(db,[row],True)
        with self.assertRaises(sqlite3.IntegrityError):
            load(db,[row],True)
        db.close()

    def test_estimate(self):
        db=sqlite3.connect(":memory:")
        db.execute("CREATE TABLE api_usage(provider,operation,reserved,actual)")
        db.execute("CREATE TABLE usage_estimates(provider,operation UNIQUE,reserved,approval)")
        db.execute("INSERT INTO api_usage VALUES('deepseek-video','fixture',7560,NULL)")
        db.commit()
        with self.assertRaises(ValueError):
            estimate(db,"fixture",0,"test")
        estimate(db,"fixture",7560,"test")
        self.assertIsNone(db.execute("SELECT actual FROM api_usage").fetchone()[0])
        self.assertEqual((7560,"ESTIMATE:test"),db.execute("SELECT reserved,approval FROM usage_estimates").fetchone())
        db.close()


if __name__=="__main__":
    unittest.main()
