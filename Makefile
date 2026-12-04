IMAGE_NAME := yubi-bond-pricing-engine

.PHONY: run test package docker-run docker-server

test:
	mvn -B test

package:
	mvn -B clean package

run: package
	java -Xms256m -Xmx512m -jar target/bond-pricing-engine-1.0.0.jar --mode=eval

server: package
	java -Xms256m -Xmx512m -jar target/bond-pricing-engine-1.0.0.jar --mode=server

docker-run:
	docker build -t $(IMAGE_NAME) . && docker run --rm $(IMAGE_NAME)

docker-server:
	docker build -t $(IMAGE_NAME) . && docker run --rm -p 8080:8080 $(IMAGE_NAME) --mode=server
