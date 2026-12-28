(ns vendor
  "Copies the rule engine from a jit-context checkout next to this repository."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]))

(def ^:private checkout "../jit-context")
(def ^:private source "scripts/jit_context/rules.clj")
(def ^:private target "src/jit_context/rules.clj")

(defn sha256 [path]
  (->> (.digest (java.security.MessageDigest/getInstance "SHA-256") (fs/read-all-bytes path))
       (map #(format "%02x" %))
       str/join))

(defn- git [& args]
  (str/trim (:out (apply p/shell {:dir checkout :out :string} "git" args))))

(defn -main []
  (when-not (str/blank? (git "status" "--porcelain" "--" source))
    (throw (ex-info (str "uncommitted changes in " checkout "/" source) {})))
  (fs/create-dirs (fs/parent target))
  (fs/copy (fs/path checkout source) target {:replace-existing true})
  (spit "vendor.edn"
        (str (pr-str {:repo "https://github.com/humorless/jit-context"
                      :commit (git "log" "-1" "--format=%H" "--" source)
                      :sha256 (sha256 target)})
             "\n"))
  (print (slurp "vendor.edn")))
