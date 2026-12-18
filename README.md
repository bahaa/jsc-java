# jsc-java

JavaScript engine for Java based on JavaScriptCore

## Building

### Linux Using Containers

1. Build builder container:

    ```shell
    # Native ARM64
    docker build -f etc/containers/linux-builder.Dockerfile -t jsc-linux-builder .
    
    # Or for x86_64 testing:
    docker build --platform linux/amd64 -f etc/containers/linux-builder.Dockerfile -t jsc-linux-builder-x64 .
    
    ```

2. Build the project and run tests:
    ```bash
    docker run --rm -it \
        -v "$PWD":/workspace \
        -v "$HOME/.m2":/root/.m2 \
        -w /workspace \
        jsc-linux-builder \
        ./mvnw clean install -Daether.syncContext.named.factory=rwlock-local
    ```