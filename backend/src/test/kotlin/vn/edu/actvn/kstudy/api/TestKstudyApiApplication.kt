package vn.edu.actvn.kstudy.api

import org.springframework.boot.fromApplication
import org.springframework.boot.with


fun main(args: Array<String>) {
	fromApplication<KstudyApiApplication>().with(TestcontainersConfiguration::class).run(*args)
}
