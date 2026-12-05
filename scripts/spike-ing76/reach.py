import sys, collections
edges = collections.defaultdict(set)
for line in open(sys.argv[1]):
    a, b = line.split()
    edges[a].add(b)
prefix = sys.argv[2]
roots = [c for c in edges if c.startswith(prefix)]
seen, stack = set(roots), list(roots)
while stack:
    c = stack.pop()
    for d in edges.get(c, ()):
        if d not in seen:
            seen.add(d); stack.append(d)
core = sorted(c for c in seen if c.startswith("br.com.febasi.ingot.") and not c.startswith(prefix))
allcore = {c for c in edges if c.startswith("br.com.febasi.ingot.") and not c.startswith(prefix)}
print("roots", len(roots), "core classes reachable", len(core), "of", len(allcore))
for k in ["java.lang.classfile", "java.lang.ScopedValue", "javax.tools", "java.net.http", "ingot.api.", "parallel.Batch", "parallel.Prefetch", "Thread$Builder"]:
    hits = sorted(c for c in seen if k in c)
    print(k, "reachable:", len(hits), hits[:4])
if len(sys.argv) > 3:
    # Path from a root to a target, to explain why a class is reachable.
    target = sys.argv[3]
    prev = {r: None for r in roots}
    q = collections.deque(roots)
    while q:
        c = q.popleft()
        if c == target:
            path = []
            while c:
                path.append(c); c = prev[c]
            print(" <- ".join(path))
            break
        for d in edges.get(c, ()):
            if d not in prev:
                prev[d] = c; q.append(d)
