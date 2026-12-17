"""Run repeatable latency and PROFILE measurements for the Neo4j lab query."""

import math
import os
import statistics
import time

from neo4j import GraphDatabase


QUERY = """
MATCH (u:User)-[:CREATED]->(b:Booking {requestNumber: $requestNumber})
      -[:FOR_ROOM]->(c:Classroom)
RETURN u.userId AS userId, b.status AS status, c.name AS classroom
"""
PROFILE_QUERY = "PROFILE " + QUERY


def prop(obj, name, default=None):
    camel = name.split("_")[0] + "".join(part.title() for part in name.split("_")[1:])
    for candidate in (name, camel):
        try:
            value = getattr(obj, candidate)
            if value is not None:
                return value
        except (AttributeError, TypeError):
            pass
        try:
            value = obj[candidate]
            if value is not None:
                return value
        except (KeyError, TypeError, AttributeError):
            pass
    return default


def collect_profile(plan, result=None):
    hits = prop(plan, "db_hits", prop(plan, "dbHits", 0)) or 0
    rows = prop(plan, "records", prop(plan, "rows", 0)) or 0
    if result is not None:
        result.append((prop(plan, "operator_type", "?"), hits, rows))
    for child in prop(plan, "children", []) or []:
        hits += collect_profile(child, result)
    return hits


def main():
    uri = os.getenv("NEO4J_URI", "bolt://localhost:7687")
    username = os.getenv("NEO4J_USERNAME", "neo4j")
    password = os.getenv("NEO4J_PASSWORD")
    request_number = os.getenv("REQUEST_NUMBER", "SYNTH-1")
    warmups = int(os.getenv("BENCH_WARMUPS", "5"))
    runs = int(os.getenv("BENCH_RUNS", "30"))
    if not password:
        raise SystemExit("Set NEO4J_PASSWORD to the Neo4j password from the server .env")

    with GraphDatabase.driver(uri, auth=(username, password)) as driver:
        driver.verify_connectivity()
        with driver.session() as session:
            size = session.run(
                "MATCH (b:Booking {experiment: $experiment}) RETURN count(b) AS bookings",
                experiment="lab4-request-index",
            ).single()["bookings"]
            print(f"Synthetic bookings in graph: {size}")
            check = session.run(
                "MATCH (b:Booking {requestNumber: $requestNumber}) "
                "RETURN count(b) AS matches",
                requestNumber=request_number,
            ).single()
            if not check or check["matches"] == 0:
                raise SystemExit(
                    f"No Booking with requestNumber={request_number!r}. "
                    "Use a value that exists, for example SYNTH-1 (without leading zeroes)."
                )

            for _ in range(warmups):
                session.run(QUERY, requestNumber=request_number).consume()

            profiled = session.run(PROFILE_QUERY, requestNumber=request_number)
            summary = profiled.consume()
            profile = summary.profile
            operators = []
            total_hits = collect_profile(profile, operators)
            print(f"PROFILE DB Hits: {total_hits}")
            print("PROFILE operators:")
            for name, hits, rows in operators:
                print(f"  {name}: DB Hits={hits}, Rows={rows}")

            samples_ms = []
            for _ in range(runs):
                started = time.perf_counter_ns()
                session.run(QUERY, requestNumber=request_number).consume()
                samples_ms.append((time.perf_counter_ns() - started) / 1_000_000)

    ordered = sorted(samples_ms)
    p95 = ordered[math.ceil(0.95 * len(ordered)) - 1]
    print(f"Request: {request_number}")
    print(f"Runs: {runs} (warmups: {warmups})")
    print("Times, ms: " + ", ".join(f"{x:.3f}" for x in samples_ms))
    print(f"Median, ms: {statistics.median(samples_ms):.3f}")
    print(f"p95, ms: {p95:.3f}")


if __name__ == "__main__":
    main()
