"""Offline SQLite test of editLocalFavorites SQL, not an Android/Room runtime test.

Run with python3 tools/tests/test-local-favorites.py. Only deterministic statement
counts and results gate the test; CPU timings include the host Python bindings.
"""
import re
import sqlite3
from pathlib import Path
from statistics import median
from time import process_time_ns


SRC = Path(__file__).resolve().parents[2] / 'app/src/main/java/com/hippo/ehviewer'
EDIT = (SRC / 'EhDB.kt').read_text().split('internal fun editLocalFavorites(')[1].split('\n    }')[0]
CHUNK = int(re.search(r'rows\.chunked\((\d+)\)', EDIT)[1])


def query(dao, method):
    source = (SRC / f'dao/{dao}.kt').read_text().split(f'fun {method}(')[0]
    return source.rsplit('@Query(', 1)[1].strip().removesuffix(')').strip('"').strip()


DELETE = query('LocalFavoritesDao', 'deleteByKey').replace(':gid', '?')
LOAD = query('HistoryDao', 'load').replace(':gid', '?')
BATCH_DELETE = query('LocalFavoritesDao', 'deleteByGids')
SET_SLOT = query('HistoryDao', 'setLocalFavoriteSlot')
# zh.22 Room @Update(HistoryInfo) binds the whole entity, then its key again.
UPDATE = ('UPDATE OR ABORT `HISTORY` SET `TIME` = ?,`READ_PAGE` = ?,`READ_TOTAL` = ?,'
          '`MODE` = ?,`GID` = ?,`TOKEN` = ?,`TITLE` = ?,`TITLE_JPN` = ?,`THUMB` = ?,'
          '`CATEGORY` = ?,`POSTED` = ?,`UPLOADER` = ?,`RATING` = ?,`SIMPLE_LANGUAGE` = ? WHERE `GID` = ?')


def fixture():
    db = sqlite3.connect(':memory:')
    if hasattr(db, 'setlimit'):
        db.setlimit(sqlite3.SQLITE_LIMIT_VARIABLE_NUMBER, 999)
    gallery = '''GID INTEGER NOT NULL PRIMARY KEY, TOKEN TEXT, TITLE TEXT, TITLE_JPN TEXT,
        THUMB TEXT, CATEGORY INTEGER NOT NULL, POSTED TEXT, UPLOADER TEXT,
        RATING REAL NOT NULL, SIMPLE_LANGUAGE TEXT'''
    db.execute(f'CREATE TABLE LOCAL_FAVORITES (TIME INTEGER NOT NULL, {gallery})')
    db.execute(f'''CREATE TABLE HISTORY (TIME INTEGER NOT NULL, READ_PAGE INTEGER NOT NULL DEFAULT 0,
        READ_TOTAL INTEGER NOT NULL DEFAULT 0, MODE INTEGER NOT NULL, {gallery})''')
    with db:
        for gid in range(1, 2001):
            fields = (gid, 'sample', f'Item {gid}', None, 'cover', 2, 'date', 'author', 4.5, 'en')
            db.execute('INSERT INTO LOCAL_FAVORITES VALUES (?,?,?,?,?,?,?,?,?,?,?)', (gid, *fields))
            db.execute('INSERT INTO HISTORY VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)',
                       (gid, gid % 21, 20, 3 if gid % 4 == 0 else 1, *fields))
    return db


# Execute the DAO statements in call order. Adds exercise only the history part:
# the unchanged putLocalFavorites insert-if-missing is not part of the benchmark.
def original(db, ids, add=False, cloud=None):
    for gid in ids:
        if not add:
            db.execute(DELETE, (gid,))
        row = db.execute(LOAD, (gid,)).fetchone()
        if row is None or (cloud is None and row[3] >= 2):
            continue
        mode = cloud + 2 if cloud is not None else int(add)
        if mode != row[3]:
            db.execute(UPDATE, (*row[:3], mode, *row[4:], gid))


def batched(db, ids, add=False, cloud=None):
    slot = cloud if cloud is not None else (-1 if add else -2)
    for start in range(0, len(ids), CHUNK):
        batch = ids[start:start + CHUNK]
        marks = ','.join('?' * len(batch))
        if not add:
            db.execute(BATCH_DELETE.replace(':gids', marks), batch)
        sql = SET_SLOT.replace(':gids', marks).replace(':slot', '?').replace(':preserveCloud', '?')
        db.execute(sql, (slot, *batch, slot, cloud is None))


def snapshot(db):
    return [db.execute(f'SELECT * FROM {t} ORDER BY GID').fetchall() for t in ('HISTORY', 'LOCAL_FAVORITES')]


def check():
    assert 'deleteByGids(gids)' in EDIT and 'setLocalFavoriteSlot(gids, slot, preserveCloud = cloudSlot == null)' in EDIT
    assert EDIT.index('history.drain()') < EDIT.index('db.runInTransaction') < EDIT.index('rows.chunked')
    assert 0 < CHUNK <= 996
    db = fixture()
    with db:
        db.execute('UPDATE HISTORY SET MODE = 0 WHERE GID = 1')
        db.execute('DELETE FROM HISTORY WHERE GID = 2')
        db.execute('DELETE FROM LOCAL_FAVORITES WHERE GID = 3')
    ids = [4, 2, 1, 3, 2**40, *range(5, 1802), 4, 1]
    for add in (True, False):
        for cloud in (None, 0, 9):
            original(db, ids, add, cloud)
            expected = snapshot(db)
            db.rollback()
            batched(db, ids, add, cloud)
            assert snapshot(db) == expected
            changes = db.total_changes
            batched(db, ids, add, cloud)
            assert db.total_changes == changes, 'retry rewrote unchanged rows'
            db.rollback()

    before = snapshot(db)
    original(db, ids)
    expected = snapshot(db)
    db.rollback()
    for op, table in [('DELETE', 'LOCAL_FAVORITES'), ('UPDATE', 'HISTORY')]:
        db.execute(f'''CREATE TEMP TRIGGER reject BEFORE {op} ON {table} WHEN OLD.GID = 901
                       BEGIN SELECT RAISE(ABORT, 'synthetic failure'); END''')
        try:
            with db:
                batched(db, ids)
        except sqlite3.IntegrityError as exc:
            assert 'synthetic failure' in str(exc)
        else:
            raise AssertionError('expected rollback')
        assert snapshot(db) == before
        db.execute('DROP TRIGGER reject')
    with db:
        batched(db, ids)
    assert snapshot(db) == expected
    db.close()


def measure(db, operation, ids):
    statements = []
    db.execute('BEGIN')
    db.set_trace_callback(statements.append)
    operation(db, ids)
    db.set_trace_callback(None)
    result = snapshot(db)
    db.rollback()
    samples = []
    for _ in range(11):
        db.execute('BEGIN')
        start = process_time_ns()
        operation(db, ids)
        samples.append(process_time_ns() - start)
        db.rollback()
    return result, len(statements), median(samples) / 1000


def benchmark():
    db = fixture()
    print('SQLite', sqlite3.sqlite_version, 'N | SQL calls zh.22 -> new | median host CPU us (11 runs)')
    for n in (0, 1, 50, 200, 900, 901, 1801):
        ids = list(range(1, n + 1))
        old, calls, cpu = measure(db, original, ids)
        new, reduced, faster = measure(db, batched, ids)
        assert new == old and calls == 3 * n - n // 4
        assert reduced == 2 * ((n + CHUNK - 1) // CHUNK)
        print(f'{n:4} | {calls:4} -> {reduced} | {cpu:.1f} -> {faster:.1f}')
    db.close()


def check_list_membership():
    # Guard the parser's read path separately from editLocalFavorites writes.
    parser = (SRC / 'client/parser/GalleryListParser.kt').read_text()
    helper = (SRC / 'EhDB.kt').read_text().split('internal fun localFavoriteIds(')[1].split('\n    }')[0]
    assert 'EhDB.containLocalFavorites(' not in parser and parser.count('EhDB.localFavoriteIds(') == 1
    assert 'dao::existingIds' in helper
    limit = int(re.search(r'gids\.chunked\((\d+)\)', helper)[1])
    assert 0 < limit <= 900
    contains = query('LocalFavoritesDao', 'contains')
    existing = query('LocalFavoritesDao', 'existingIds')
    db = fixture()
    rows = [(3, 0), (3, -2), (2**40, -1), (4, 9), (3, -2)]
    rows.extend((gid, -2) for gid in range(1, 1802))
    for removed in (False, True):
        if removed:
            db.execute('DELETE FROM LOCAL_FAVORITES WHERE GID = 3')
        expected = [slot if slot >= 0 else db.execute(contains, {'gid': gid}).fetchone()[0] - 2
                    for gid, slot in rows]
        ids = list(dict.fromkeys(gid for gid, slot in rows if slot < 0))
        local = set()
        for start in range(0, len(ids), limit):
            batch = ids[start:start + limit]
            sql = existing.replace(':ids', ','.join('?' * len(batch)))
            local.update(gid for gid, in db.execute(sql, batch))
        assert expected == [slot if slot >= 0 else (-1 if gid in local else -2) for gid, slot in rows]
    db.close()
    print('PASS: list membership DAO equivalence, duplicate and cloud rows, chunk boundaries, local edit')


if __name__ == '__main__':
    check_list_membership()
    check()
    benchmark()
