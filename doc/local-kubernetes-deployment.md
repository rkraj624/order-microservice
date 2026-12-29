# Local Kubernetes Deployment Guide (Docker Desktop on macOS)

This guide walks through containerizing **`order-microservice`** and deploying it to a local Kubernetes cluster using **Docker Desktop on macOS**.

## Project Snapshot

Details derived from the current repository configuration:

| Setting | Value |
| --- | --- |
| Application name | `order-microservice` |
| Framework | Spring Boot `4.2.1` (`spring-boot-starter-webmvc`) |
| Java version | `25` (`pom.xml` → `<java.version>25</java.version>`) |
| Build tool | Maven Wrapper (`./mvnw`, Maven `3.10.2`) |
| Artifact | `target/order-microservice-0.0.1-SNAPSHOT.jar` |
| Default port | `8080` |
| Available endpoint | `GET /orders` (returns 50 generated mock orders) |
| Host architecture | Apple Silicon (`arm64`) — Docker Desktop builds `linux/arm64` natively |

> [!NOTE]
> **`mysql-connector-j` is currently unused:** `pom.xml` includes `com.mysql:mysql-connector-j` (`runtime` scope), but there is no JPA/JDBC starter or datasource configuration in `src/main/resources/application.properties`. `OrderService` currently generates orders in memory, so **you do not need to deploy MySQL** to run this service right now. See [Future Steps](#future-steps) when you are ready to wire up a database.

> [!NOTE]
> **No Actuator health endpoint yet:** `spring-boot-starter-actuator` is not in `pom.xml`, so `/actuator/health` is not exposed. The Kubernetes probes below use a `tcpSocket` check on port `8080` instead of polling `/orders` (which generates 50 objects per request).

---

## Prerequisites: Enable Kubernetes in Docker Desktop

1. Open **Docker Desktop** on your Mac.
2. Go to **Settings** (gear icon) → **Kubernetes**.
3. Check **Enable Kubernetes**.
4. For the simplest local workflow, choose **`kubeadm`** as the cluster provisioning option if your Docker Desktop version offers a choice between `kubeadm` and `kind`:
   - **`kubeadm`:** Shares Docker Desktop's local image store automatically, so images built with `docker build` are immediately visible to Kubernetes.
   - **`kind`:** Runs nodes in separate containers with isolated image stores, so you must explicitly load local images into the cluster (see [If using `kind` mode](#if-using-kind-mode) below).
5. Click **Apply & Restart** and wait until Kubernetes shows as **Running**.
6. Verify your CLI and active context in Terminal:

```bash
docker --version
kubectl config get-contexts
kubectl config use-context docker-desktop
kubectl get nodes
```

Expected output shows a single node (e.g., `docker-desktop`) in `Ready` status.

---

## Step 1: Create `.dockerignore` and `Dockerfile`

Run the following from the project root (`/Users/rkraj/Desktop/order-microservice`).

### 1.1 Create `.dockerignore`

Prevents copying local build artifacts, IDE metadata, and Git history into the Docker build context:

```text
target/
.git/
.gitignore
.idea/
doc/
HELP.md
*.md
```

### 1.2 Create `Dockerfile`

This uses a multi-stage build:
- **Build stage:** `eclipse-temurin:25-jdk` compiles and packages the JAR using `./mvnw`.
- **Runtime stage:** `eclipse-temurin:25-jre` runs only the compiled JAR as a non-root user.

```dockerfile
# --- Build stage ---
FROM eclipse-temurin:25-jdk AS builder
WORKDIR /app

# Copy Maven wrapper and project descriptor first
COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN chmod +x mvnw

# Copy source code and build the executable JAR
COPY src src
RUN ./mvnw -B -DskipTests clean package

# --- Runtime stage ---
FROM eclipse-temurin:25-jre
WORKDIR /app

# Run as a non-root user
RUN groupadd --system spring && useradd --system --gid spring spring
USER spring:spring

COPY --from=builder /app/target/order-microservice-0.0.1-SNAPSHOT.jar app.jar

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
```

> [!TIP]
> To speed up repeat builds on Docker Desktop (BuildKit is enabled by default), you can cache Maven dependencies by changing the build line to:
> ```dockerfile
> RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -DskipTests clean package
> ```
> For a smaller runtime image, you can also swap `eclipse-temurin:25-jre` for `eclipse-temurin:25-jre-alpine` (with `addgroup -S spring && adduser -S spring -G spring` for Alpine user creation).

---

## Step 2: Build and Smoke-Test the Docker Image

1. Build the image locally (matching the version in `pom.xml`):

```bash
docker build -t order-microservice:0.0.1-SNAPSHOT .
```

2. Confirm the image is present:

```bash
docker images order-microservice
```

3. *(Optional)* Quick smoke test with plain Docker before moving to Kubernetes:

```bash
docker run --rm --name order-test -p 8080:8080 order-microservice:0.0.1-SNAPSHOT
```

In a second terminal:

```bash
curl http://localhost:8080/orders
```

Stop the test container (`Ctrl+C`) before deploying the Kubernetes Service on port `8080`.

### If using `kind` mode

If you enabled Kubernetes in Docker Desktop using `kind` instead of `kubeadm`, the cluster nodes do not share your local Docker image store. Load the image into your `kind` cluster after every rebuild:

```bash
# Find your kind cluster name (if the kind CLI is installed via `brew install kind`)
kind get clusters

# Load the locally built image into the cluster
kind load docker-image order-microservice:0.0.1-SNAPSHOT --name <cluster-name>
```

---

## Step 3: Create Kubernetes Manifests

Create a `k8s/` folder in the project root with the two manifests below.

### 3.1 `k8s/deployment.yaml`

```yaml
apiVersion: apps/v1
kind: Deployment
metadata:
  name: order-microservice
  labels:
    app: order-microservice
spec:
  replicas: 1
  selector:
    matchLabels:
      app: order-microservice
  template:
    metadata:
      labels:
        app: order-microservice
    spec:
      containers:
        - name: order-microservice
          image: order-microservice:0.0.1-SNAPSHOT
          # Use the locally built image instead of pulling from a remote registry
          imagePullPolicy: Never
          ports:
            - containerPort: 8080
          resources:
            requests:
              cpu: "100m"
              memory: "256Mi"
            limits:
              cpu: "500m"
              memory: "512Mi"
          readinessProbe:
            tcpSocket:
              port: 8080
            initialDelaySeconds: 10
            periodSeconds: 10
          livenessProbe:
            tcpSocket:
              port: 8080
            initialDelaySeconds: 20
            periodSeconds: 15
```

> [!IMPORTANT]
> Setting `imagePullPolicy: Never` is essential when using a local image that has not been pushed to a registry. If you switch to a remote registry (or use a `:latest` tag without `Never`), Kubernetes will try to pull externally and fail with `ImagePullBackOff` / `ErrImagePull`.

### 3.2 `k8s/service.yaml`

Docker Desktop for Mac supports `type: LoadBalancer` locally and binds it directly to `localhost`:

```yaml
apiVersion: v1
kind: Service
metadata:
  name: order-microservice
  labels:
    app: order-microservice
spec:
  type: LoadBalancer
  selector:
    app: order-microservice
  ports:
    - name: http
      protocol: TCP
      port: 8080
      targetPort: 8080
```

> [!TIP]
> If port `8080` is already in use on your Mac, change `port` (e.g., to `8081`) while keeping `targetPort: 8080`, or change `type: LoadBalancer` to `type: ClusterIP` and access the app with `kubectl port-forward`.

---

## Step 4: Deploy to Local Kubernetes

Apply the manifests:

```bash
kubectl apply -f k8s/
```

Watch the rollout and inspect resources:

```bash
kubectl rollout status deployment/order-microservice
kubectl get deployments,pods,svc -l app=order-microservice
```

You should see the pod in `Running` status with `READY 1/1`, and the `order-microservice` service with `EXTERNAL-IP: localhost` (when using `LoadBalancer`).

---

## Step 5: Verify the Deployment

### Test the API

With `type: LoadBalancer`:

```bash
curl http://localhost:8080/orders
```

*(Alternative)* If you used `ClusterIP` instead of `LoadBalancer`:

```bash
kubectl port-forward svc/order-microservice 8080:8080
# In another terminal:
curl http://localhost:8080/orders
```

You should receive a JSON array containing 50 generated order objects (`id`, `amount`, `description`).

### Check Logs

```bash
kubectl logs -l app=order-microservice -f
```

---

## Step 6: Rebuilding After Code Changes

When you modify the code:

```bash
# Option A: Bump version tag (recommended)
docker build -t order-microservice:0.0.2-SNAPSHOT .
# Update image tag in k8s/deployment.yaml, then:
kubectl apply -f k8s/deployment.yaml

# Option B: Reuse the same tag and force a restart
docker build -t order-microservice:0.0.1-SNAPSHOT .
# (If using kind mode, run `kind load docker-image ...` here)
kubectl rollout restart deployment/order-microservice
kubectl rollout status deployment/order-microservice
```

---

## Step 7: Clean Up

Remove the Kubernetes resources:

```bash
kubectl delete -f k8s/
```

Optionally remove the local Docker image:

```bash
docker rmi order-microservice:0.0.1-SNAPSHOT
```

---

## Troubleshooting

| Issue | Likely Cause | Fix |
| --- | --- | --- |
| `ErrImagePull` / `ImagePullBackOff` | Image missing from Kubernetes runtime or pull policy trying a remote registry | Verify tag matches `docker images`, confirm `imagePullPolicy: Never`, and if using `kind` mode run `kind load docker-image ...`. |
| `EXTERNAL-IP` stuck on `<pending>` or port conflict | Another process (local Spring Boot or container) is bound to `8080` | Check `lsof -i :8080`, stop the conflicting process, or change `service.yaml` `port` (e.g. `8081`) / use `ClusterIP` + `kubectl port-forward`. |
| Pod `OOMKilled` / restarting | JVM exceeding `512Mi` memory limit | Raise `limits.memory` in `k8s/deployment.yaml` (e.g., to `768Mi`) or check `kubectl describe pod -l app=order-microservice`. |
| `kubectl` connects to wrong cluster | Active context is not Docker Desktop | Run `kubectl config use-context docker-desktop`. |
| `mvnw: Permission denied` in Docker build | Execute bit missing | Ensure `RUN chmod +x mvnw` is present in the `Dockerfile`. |
| Inspect pod events / startup errors | General startup failure | Run `kubectl describe pod -l app=order-microservice` and `kubectl logs -l app=order-microservice`. |

---

## Future Steps

Once the basic local deployment is working, consider these follow-ups as the service grows:

1. **Add Spring Boot Actuator** (`spring-boot-starter-actuator` in `pom.xml`) and enable probes so Kubernetes can use real health endpoints:
   - `readinessProbe`: `httpGet` → `/actuator/health/readiness` on port `8080`
   - `livenessProbe`: `httpGet` → `/actuator/health/liveness` on port `8080`
2. **Wire up MySQL** (when replacing the mock list in `OrderService`):
   - Add `spring-boot-starter-data-jpa` (or `spring-boot-starter-jdbc`).
   - Externalize `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, and `SPRING_DATASOURCE_PASSWORD` via Kubernetes `ConfigMap` and `Secret` (never hardcode credentials in manifests or `application.properties`).
   - Deploy MySQL locally as a Kubernetes `StatefulSet`/`Deployment` with a `PersistentVolumeClaim`, or point the pod to a MySQL instance on your Mac via `host.docker.internal:3306`.
3. **Add a dedicated namespace** (e.g., `kubectl create namespace orders-dev` and apply with `-n orders-dev`) to keep local workloads organized.
4. **Push to a container registry** (Docker Hub, GitHub Container Registry, etc.) and remove `imagePullPolicy: Never` before deploying to any remote Kubernetes cluster.
