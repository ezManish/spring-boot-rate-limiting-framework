// Fixed-rate loopback driver for dedicated TrafficControl QA applications on
// ports 18501 through 18505 by default. Includes queue delay and counts missed arrivals.
package main

import (
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"net/http"
	"os"
	"sync"
	"time"
)

type result struct {
	Workers                                                                                       int
	Scenario                                                                                      string
	Nodes, OfferedPerSecond, Seconds, Scheduled, Enforced, Denied, MissingHeaders, Failed, Missed int
	DispatchMean, HTTPMean, HTTP99, Elapsed, P50ms, P95ms, P99ms, Maxms                           float64
}
type worker struct {
	result
	hist    [30001]int
	service [30001]int
}

func main() {
	nodes := flag.Int("nodes", 1, "QA instances")
	base := flag.Int("base", 18501, "first QA port (18501 or 18511)")
	rate := flag.Int("rate", 10000, "scheduled requests per second")
	duration := flag.Int("seconds", 300, "measurement seconds")
	scenario := flag.String("scenario", "uniform", "uniform, hot or baseline")
	pool := flag.Int("workers", 96, "concurrent requests (96 or 192)")
	flag.Parse()
	if *pool != 96 && *pool != 192 {
		panic("workers must be 96 or 192")
	}
	if (*base != 18501 && *base != 18511) || *nodes < 1 || *nodes > 5 || *rate < 1 || *rate > 30000 || *duration < 1 || *duration > 300 || (*scenario != "uniform" && *scenario != "hot" && *scenario != "baseline") {
		panic("invalid test configuration")
	}
	tr := &http.Transport{MaxIdleConns: 128, MaxIdleConnsPerHost: 128, DisableCompression: true}
	client := http.Client{Transport: tr, Timeout: 2 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	path := "/api/alg/token-bucket"
	if *scenario == "baseline" {
		path = "/api/unprotected"
	}
	urls := make([]string, *nodes)
	for i := range urls {
		urls[i] = fmt.Sprintf("http://127.0.0.1:%d%s", *base+i, path)
	}
	ips := make([]string, 65536)
	for i := range ips {
		ips[i] = fmt.Sprintf("198.18.%d.%d", i/256, i%256)
	}
	// Avoid accidentally benchmarking a different application.
	for _, url := range urls {
		resp, err := client.Get(url)
		if err != nil {
			panic(err)
		}
		if resp.StatusCode != 200 || (*scenario != "baseline" && resp.Header.Get("X-RateLimit-Limit") != "5") {
			panic("QA endpoint validation failed")
		}
		resp.Body.Close()
	}
	totals := result{Workers: *pool, Scenario: *scenario, Nodes: *nodes, OfferedPerSecond: *rate, Seconds: *duration, Scheduled: *rate * *duration}
	workers := make([]worker, *pool)
	var wg sync.WaitGroup
	start := time.Now().Add(50 * time.Millisecond)
	for w := range workers {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			stats := &workers[i]
			for j := i; j < totals.Scheduled; j += len(workers) {
				target := start.Add(time.Duration(int64(j) * 1e9 / int64(*rate)))
				time.Sleep(time.Until(target))
				if time.Since(target) > 250*time.Millisecond {
					stats.Missed++
					continue
				}
				index := j % len(ips)
				if *scenario == "hot" && j%5 != 0 {
					index = (j/5*4 + j%5 - 1) % 655
				} else if *scenario == "hot" {
					index = 655 + (j/5)%(len(ips)-655)
				}
				req, _ := http.NewRequest(http.MethodGet, urls[j%*nodes], nil)
				req.Header.Set("X-Forwarded-For", ips[index])
				// Separate scheduling and request preparation from the HTTP round trip.
				sent := time.Now()
				resp, err := client.Do(req)
				if err == nil {
					_, err = io.Copy(io.Discard, resp.Body)
					resp.Body.Close()
				}
				switch {
				case err != nil:
					stats.Failed++
				case resp.StatusCode != 200 && resp.StatusCode != 429:
					stats.Failed++
				case *scenario != "baseline" && resp.Header.Get("X-RateLimit-Limit") != "5":
					stats.MissingHeaders++
				case resp.StatusCode == 429:
					stats.Denied++
				default:
					stats.Enforced++
				}
				now := time.Now()
				stats.DispatchMean += float64(sent.Sub(target).Nanoseconds()) / 1e6
				stats.HTTPMean += float64(now.Sub(sent).Nanoseconds()) / 1e6
				stats.service[min((now.Sub(sent).Microseconds()+99)/100, 30000)]++
				us := now.Sub(target).Microseconds()
				stats.hist[min((us+99)/100, 30000)]++
				stats.Maxms = max(stats.Maxms, float64(us)/1000)
			}
		}(w)
	}
	wg.Wait()
	totals.Elapsed = time.Since(start).Seconds()
	var hist, service [30001]int
	for i := range workers {
		s := &workers[i]
		totals.DispatchMean += s.DispatchMean
		totals.HTTPMean += s.HTTPMean
		totals.Enforced += s.Enforced
		totals.Denied += s.Denied
		totals.Failed += s.Failed
		totals.Missed += s.Missed
		totals.MissingHeaders += s.MissingHeaders
		totals.Maxms = max(totals.Maxms, s.Maxms)
		for j, v := range s.hist {
			hist[j] += v
			service[j] += s.service[j]
		}
	}
	percentile := func(hist []int, p int) float64 {
		want := ((totals.Scheduled-totals.Missed)*p + 99) / 100
		for j, v := range hist {
			want -= v
			if want <= 0 {
				return float64(j) / 10
			}
		}
		return -1
	}
	totals.P50ms = percentile(hist[:], 50)
	totals.P95ms = percentile(hist[:], 95)
	totals.P99ms = percentile(hist[:], 99)
	totals.HTTP99 = percentile(service[:], 99)
	totals.DispatchMean /= float64(max(1, totals.Scheduled-totals.Missed))
	totals.HTTPMean /= float64(max(1, totals.Scheduled-totals.Missed))
	json.NewEncoder(os.Stdout).Encode(totals)
}
