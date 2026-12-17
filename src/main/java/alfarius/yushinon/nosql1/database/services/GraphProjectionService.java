package alfarius.yushinon.nosql1.database.services;

import alfarius.yushinon.nosql1.database.repositories.BidRepository;
import alfarius.yushinon.nosql1.database.repositories.UserRepository;
import alfarius.yushinon.nosql1.entity.Bid;
import alfarius.yushinon.nosql1.entity.TimeWindow;
import alfarius.yushinon.nosql1.entity.User;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Rebuildable graph projection. PostgreSQL and MongoDB remain the sources of truth.
 */
@Service
public class GraphProjectionService {
    private final Neo4jClient neo4j;
    private final BidRepository bids;
    private final UserRepository users;
    public GraphProjectionService(Neo4jClient neo4j, BidRepository bids, UserRepository users) {
        this.neo4j = neo4j;
        this.bids = bids;
        this.users = users;
    }

    @Transactional("graphTransactionManager")
    public void initialize() {
        neo4j.query("CREATE CONSTRAINT user_id IF NOT EXISTS FOR (n:User) REQUIRE n.userId IS UNIQUE").run();
        neo4j.query("CREATE CONSTRAINT classroom_id IF NOT EXISTS FOR (n:Classroom) REQUIRE n.classroomId IS UNIQUE").run();
        neo4j.query("CREATE CONSTRAINT slot_id IF NOT EXISTS FOR (n:TimeSlot) REQUIRE n.slotId IS UNIQUE").run();
        neo4j.query("CREATE CONSTRAINT booking_id IF NOT EXISTS FOR (n:Booking) REQUIRE n.bidId IS UNIQUE").run();
        neo4j.query("CREATE CONSTRAINT tag_name IF NOT EXISTS FOR (n:Tag) REQUIRE n.name IS UNIQUE").run();
    }

    @Transactional("graphTransactionManager")
    public void rebuild() {
        initialize();
        neo4j.query("MATCH (n) WHERE any(label IN labels(n) WHERE label IN ['User','Booking','Classroom','TimeSlot','Tag']) DETACH DELETE n").run();
        for (User u : users.findAll()) syncUser(u);
        for (Bid b : bids.findAll()) syncBid(b);
    }

    @Transactional("graphTransactionManager")
    public void syncBid(Bid bid) {
        if (bid.getApplicant() == null || bid.getApplicant().getId() == null || bid.getId() == null) return;
        long uid = bid.getApplicant().getId();
        String username = bid.getApplicant().getUsername();
        neo4j.query("MERGE (u:User {userId:$uid}) SET u.username=$username").bind(uid).to("uid").bind(username).to("username").run();
        neo4j.query("MERGE (b:Booking {bidId:$id}) SET b.status=$status,b.createdAt=$created,b.updatedAt=$updated,b.requestNumber=$request, b.synthetic=false").bind(bid.getId()).to("id").bind(bid.getStatus()).to("status").bind(Objects.toString(bid.getUpdatedAt(), "")).to("created").bind(Objects.toString(bid.getUpdatedAt(), "")).to("updated").bind(bid.getId()).to("request").run();
        neo4j.query("MATCH (u:User {userId:$uid}),(b:Booking {bidId:$id}) MERGE (u)-[r:CREATED {relId:$rel}]->(b) SET r.createdAt=$at").bind(uid).to("uid").bind(bid.getId()).to("id").bind("CREATED:" + uid + ":" + bid.getId()).to("rel").bind(Objects.toString(bid.getUpdatedAt(), "")).to("at").run();
        neo4j.query("MATCH (b:Booking {bidId:$id})-[r:FOR_ROOM|IN_SLOT|TAGGED]->() DELETE r").bind(bid.getId()).to("id").run();
        if (bid.getClassroom() != null && bid.getClassroom().getId() != null) {
            Long cid = bid.getClassroom().getId();
            String name = bid.getClassroom().getName();
            neo4j.query("MERGE (c:Classroom {classroomId:$id}) SET c.name=$name").bind(cid).to("id").bind(name).to("name").run();
            neo4j.query("MATCH (b:Booking {bidId:$bid}),(c:Classroom {classroomId:$cid}) MERGE (b)-[r:FOR_ROOM {relId:$rel}]->(c) SET r.updatedAt=$at").bind(bid.getId()).to("bid").bind(cid).to("cid").bind("FOR_ROOM:" + bid.getId() + ":" + cid).to("rel").bind(Objects.toString(bid.getUpdatedAt(), "")).to("at").run();
        }
        if (bid.getTimeWindows() != null) for (TimeWindow slot : bid.getTimeWindows())
            if (slot.getId() != null) {
                neo4j.query("MERGE (s:TimeSlot {slotId:$id}) SET s.start=$start,s.end=$end").bind(slot.getId()).to("id").bind(Objects.toString(slot.getTimeStart(), "")).to("start").bind(Objects.toString(slot.getTimeEnd(), "")).to("end").run();
                neo4j.query("MATCH (b:Booking {bidId:$bid}),(s:TimeSlot {slotId:$sid}) MERGE (b)-[r:IN_SLOT {relId:$rel}]->(s)").bind(bid.getId()).to("bid").bind(slot.getId()).to("sid").bind("IN_SLOT:" + bid.getId() + ":" + slot.getId()).to("rel").run();
            }
        if (bid.getTags() != null) for (String raw : bid.getTags())
            if (raw != null && !raw.isBlank()) {
                String tag = raw.trim().toLowerCase(Locale.ROOT);
                neo4j.query("MERGE (t:Tag {name:$name})").bind(tag).to("name").run();
                neo4j.query("MATCH (b:Booking {bidId:$bid}),(t:Tag {name:$tag}) MERGE (b)-[r:TAGGED {relId:$rel}]->(t)").bind(bid.getId()).to("bid").bind(tag).to("tag").bind("TAGGED:" + bid.getId() + ":" + tag).to("rel").run();
            }
        recomputeInteractions(uid);
    }

    public void syncUser(User u) {
        if (u != null)
            neo4j.query("MERGE (n:User {userId:$id}) SET n.username=$name,n.role=$role").bind(u.getId()).to("id").bind(u.getUsername()).to("name").bind(String.valueOf(u.getRole())).to("role").run();
    }

    private void recomputeInteractions(long uid) {
        neo4j.query("MATCH (u:User {userId:$uid})-[r:INTERACTED]->() DELETE r").bind(uid).to("uid").run();
        neo4j.query("MATCH (u:User {userId:$uid})-[:CREATED]->(b:Booking)-[:FOR_ROOM]->(c:Classroom) WHERE b.status IN ['PENDING','APPROVED'] WITH u,c,count(b) AS n, max(b.updatedAt) AS last MERGE (u)-[r:INTERACTED {relId:'INTERACTED:'+u.userId+':'+c.classroomId}]->(c) SET r.count=n,r.lastAt=last").bind(uid).to("uid").run();
    }

    public List<Map<String, Object>> common(long a, long b) {
        return neo4j.query("MATCH (a:User {userId:$a})-[:INTERACTED]->(c:Classroom)<-[:INTERACTED]-(b:User {userId:$b}) RETURN c.classroomId AS id,c.name AS name").bind(a).to("a").bind(b).to("b").fetch().all().stream().map(x -> (Map<String, Object>) x).toList();
    }

    public double similarity(long a, long b) {
        var rows = neo4j.query("MATCH (u:User) WHERE u.userId IN [$a,$b] OPTIONAL MATCH (u)-[:INTERACTED]->(c:Classroom) WITH u,collect(DISTINCT 'C:'+c.classroomId) AS rooms OPTIONAL MATCH (u)-[:CREATED]->(x:Booking)-[:TAGGED]->(t:Tag) WHERE x.status IN ['PENDING','APPROVED'] WITH u,rooms+collect(DISTINCT 'T:'+t.name) AS f ORDER BY u.userId WITH collect(f) AS fs WITH fs[0] AS A,fs[1] AS B WITH A,B,size([x IN A WHERE x IN B]) AS common RETURN CASE WHEN size(A)+size(B)-common=0 THEN 0.0 ELSE toFloat(common)/(size(A)+size(B)-common) END AS score").bind(a).to("a").bind(b).to("b").fetch().all();
        return rows.isEmpty() ? 0 : ((Number) rows.iterator().next().get("score")).doubleValue();
    }

    public List<Map<String, Object>> similar(long id) {
        return neo4j.query("MATCH (me:User {userId:$id}),(other:User) WHERE me<>other WITH me,other,size([(me)-[:INTERACTED]->(c)<-[:INTERACTED]-(other) | c])+size([(me)-[:CREATED]->(:Booking)-[:TAGGED]->(t)<-[:TAGGED]-(:Booking)<-[:CREATED]-(other) | t]) AS common OPTIONAL MATCH (me)-[:INTERACTED]->(c1:Classroom) WITH me,other,common,count(DISTINCT c1)+size([(me)-[:CREATED]->(:Booking)-[:TAGGED]->(t:Tag) | t]) AS ma OPTIONAL MATCH (other)-[:INTERACTED]->(c2:Classroom) WITH other,common,ma,count(DISTINCT c2)+size([(other)-[:CREATED]->(:Booking)-[:TAGGED]->(t:Tag) | t]) AS mb RETURN other.userId AS userId,CASE WHEN ma+mb-common=0 THEN 0.0 ELSE toFloat(common)/(ma+mb-common) END AS score ORDER BY score DESC LIMIT 10").bind(id).to("id").fetch().all().stream().map(x -> (Map<String, Object>) x).toList();
    }

    public List<Map<String, Object>> recommendations(long id) {
        return neo4j.query("MATCH (me:User {userId:$id}),(other:User) WHERE me<>other MATCH (me)-[:INTERACTED]->(shared:Classroom)<-[:INTERACTED]-(other) WITH me,other,count(DISTINCT shared) AS overlap OPTIONAL MATCH (other)-[:INTERACTED]->(room:Classroom) WHERE NOT (me)-[:INTERACTED]->(room) RETURN room.classroomId AS id,room.name AS name,sum(overlap) AS score ORDER BY score DESC LIMIT 5").bind(id).to("id").fetch().all().stream().map(x -> (Map<String, Object>) x).toList();
    }

    public Map<String, Object> graphData() {
        var nodes = neo4j.query("MATCH (n) WHERE any(label IN labels(n) WHERE label IN ['User','Booking','Classroom','TimeSlot','Tag']) RETURN elementId(n) AS id, labels(n) AS labels, properties(n) AS properties LIMIT 500").fetch().all();
        var edges = neo4j.query("MATCH (a)-[r]->(b) WHERE any(label IN labels(a) WHERE label IN ['User','Booking','Classroom','TimeSlot','Tag']) AND any(label IN labels(b) WHERE label IN ['User','Booking','Classroom','TimeSlot','Tag']) RETURN elementId(a) AS source,elementId(b) AS target,type(r) AS type,properties(r) AS properties LIMIT 1000").fetch().all();
        return Map.of("nodes", nodes, "edges", edges);
    }
}
